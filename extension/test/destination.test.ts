import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test, type TestContext } from "node:test";
import { Apis, MusicBrainzTurn, musicBrainzPages } from "../src/apis.ts";
import { decide, type Decision } from "../src/destination.ts";
import type { Fetcher, Init } from "../src/http.ts";
import { lookFor } from "../src/matcher.ts";
import type { Metadata, Service } from "../src/services.ts";
import { embedOf, fixture, internet, spotifyAlbumEmbed, spotifyEmbed, type Answer, type Answered, type Internet } from "./support.ts";

const TRACK = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT";
const ALBUM = "https://open.spotify.com/album/2noRn2Aes5aoNVsU6iWThc";
const ARTIST = "https://open.spotify.com/artist/0gxyHStUsqpMadRV0Di1Qt";
/** Where each is read: Spotify's own page names it only to link previews and bots. */
const TRACK_EMBED = "https://open.spotify.com/embed/track/4cOdK2wGLETKBW3PvgPWqT";
const ALBUM_EMBED = "https://open.spotify.com/embed/album/2noRn2Aes5aoNVsU6iWThc";
const ARTIST_EMBED = "https://open.spotify.com/embed/artist/0gxyHStUsqpMadRV0Di1Qt";

/** Whether [url] was sent to TIDAL's API, by its host, not by text that could be anywhere in it. */
function toTidal(url: string): boolean {
  return new URL(url).host === "api.tidal.com";
}

/** Each wait between two requests to MusicBrainz, in ms, as asked of the tests' pause, which waits for nothing. */
const musicBrainzWaits: number[] = [];

function run(url: string, preferred: Service, net: Internet): Promise<Decision> {
  return decide(url, preferred, { fetch: net.fetch, country: "US", pause: async (ms) => void musicBrainzWaits.push(ms) });
}

/** MusicBrainz's answer for a page it links to no artist, as it answered on 2026-12-06. */
const MUSICBRAINZ_NOBODY: [string, Answer] = ["https://musicbrainz.org/ws/2/url?", { status: 404, text: fixture("musicbrainz-not-found.json") }];

/** What YouTube Music says of someone's own upload, which isn't a song or an official video. */
const ugcVideo = JSON.stringify({ videoType: { musicVideoType: "MUSIC_VIDEO_TYPE_UGC" } });

const spotifyTrackPage: [string, string] = [TRACK_EMBED, fixture("spotify-embed-track.html")];

test("a song found exactly opens on the same song", async () => {
  const net = internet([spotifyTrackPage, ["https://itunes.apple.com/search", fixture("itunes-search-song.json")]]);
  assert.deepEqual(await run(TRACK, "applemusic", net), {
    kind: "go",
    how: "exact",
    url: "https://music.apple.com/us/album/never-gonna-give-you-up/1773292758?i=1773293184&uo=4",
  });
});

test("an Apple Music album link with a song in it finds the song, from the Apple lookup", async () => {
  const net = internet([
    ["https://itunes.apple.com/lookup", fixture("itunes-lookup-song.json")],
    ["https://music.youtube.com/youtubei/v1/search", fixture("ytm-search-songs.json")],
  ]);
  const decision = await run("https://music.apple.com/us/album/never-gonna-give-you-up/1?i=1773293184", "youtubemusic", net);
  assert.equal(decision.kind, "go");
  assert.ok(decision.kind === "go" && decision.how === "exact" && decision.url.startsWith("https://music.youtube.com/watch?v="));
});

test("an album is found on the services that can look one up", async () => {
  const net = internet([
    [ALBUM_EMBED, fixture("spotify-embed-album.html")],
    ["https://music.youtube.com/youtubei/v1/search", fixture("ytm-search-albums.json")],
  ]);
  const decision = await run(ALBUM, "youtubemusic", net);
  assert.ok(decision.kind === "go" && decision.how === "exact" && decision.url.startsWith("https://music.youtube.com/browse/"));
});

test("an artist is found by name", async () => {
  const net = internet([
    [ARTIST_EMBED, fixture("spotify-embed-artist.html")],
    ["https://music.youtube.com/youtubei/v1/search", fixture("ytm-search-artists.json")],
  ]);
  const decision = await run(ARTIST, "youtubemusic", net);
  assert.equal(decision.kind, "go");
});

test("a song only the search has: Spotify has no match, so the service's own search opens", async () => {
  const net = internet([
    [TRACK_EMBED, spotifyEmbed("Quiet Unreleased Thing", "Nobody Known", 200_000)],
    ["https://itunes.apple.com/search", JSON.stringify({ resultCount: 0, results: [] })],
  ]);
  assert.deepEqual(await run(TRACK, "applemusic", net), {
    kind: "go",
    how: "search",
    url: "https://music.apple.com/search?term=Quiet%20Unreleased%20Thing%20Nobody%20Known",
  });
});

test("an edition tag the other service doesn't use is left out of the search", async () => {
  const net = internet([[TRACK_EMBED, spotifyEmbed("Song Name - Remastered 2011", "Some Artist", 200_000)]]);
  assert.deepEqual(await run(TRACK, "amazonmusic", net), {
    kind: "go",
    how: "search",
    url: "https://music.amazon.com/search/Song%20Name%20Some%20Artist",
  });
});

test("a link already in the preferred service is left alone, without asking anyone", async () => {
  const net = internet([]);
  assert.deepEqual(await run(TRACK, "spotify", net), { kind: "leave" });
  assert.deepEqual(net.asked, []);
});

test("a page that isn't a music link is left alone", async () => {
  const net = internet([]);
  assert.deepEqual(await run("https://open.spotify.com/", "deezer", net), { kind: "leave" });
  assert.deepEqual(await run("https://www.youtube.com/@someone", "deezer", net), { kind: "leave" });
  assert.deepEqual(await run("not a url", "deezer", net), { kind: "leave" });
  assert.deepEqual(net.asked, []);
});

test("when the service can't be read, the original link opens", async () => {
  assert.deepEqual(await run(TRACK, "applemusic", internet([[TRACK_EMBED, "unreachable"]])), { kind: "leave" });
  assert.deepEqual(await run(TRACK, "applemusic", internet([[TRACK_EMBED, { status: 500 }]])), { kind: "leave" });
  assert.deepEqual(await run(TRACK, "applemusic", internet([[TRACK_EMBED, "<html>nothing here</html>"]])), { kind: "leave" });
});

test("when the lookup can't answer, the original link opens rather than a guess", async () => {
  const offline = internet([spotifyTrackPage, ["https://itunes.apple.com/search", "unreachable"]]);
  assert.deepEqual(await run(TRACK, "applemusic", offline), { kind: "leave" });
  const refused = internet([spotifyTrackPage, ["https://itunes.apple.com/search", { status: 503 }]]);
  assert.deepEqual(await run(TRACK, "applemusic", refused), { kind: "leave" });
  const busy = internet([spotifyTrackPage, ["https://api.deezer.com/search", JSON.stringify({ error: { type: "Exception" } })]]);
  assert.deepEqual(await run(TRACK, "deezer", busy), { kind: "leave" });
});

test("a song matched on Deezer by name, artist and length, not by the remix above it", async () => {
  const net = internet([spotifyTrackPage, ["https://api.deezer.com/search/track", fixture("deezer-search-track.json")]]);
  assert.deepEqual(await run(TRACK, "deezer", net), { kind: "go", how: "exact", url: "https://www.deezer.com/track/14408104" });
});

/** TIDAL's lookup of the song's ISRC, which Deezer's search gives; TIDAL's own search wants a signed-in user. */
const TIDAL_ISRC = "https://api.tidal.com/v1/tracks?isrc=GBARL9300135&limit=100&countryCode=US";

test("a song on TIDAL is found by the ISRC Deezer gives, on its most played release, not by its remixes", async () => {
  const tokens: string[] = [];
  const net = internet([
    spotifyTrackPage,
    ["https://api.deezer.com/search/track", fixture("deezer-search-track-isrc.json")],
    [TIDAL_ISRC, (_url, init) => {
      tokens.push(init?.headers?.["x-tidal-token"] ?? "");
      return fixture("tidal-tracks-isrc.json");
    }],
    ["https://api.tidal.com/v1/tracks?isrc=", JSON.stringify({ items: [], totalNumberOfItems: 0 })],
  ]);
  assert.deepEqual(await run(TRACK, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/track/491206012" });
  assert.deepEqual(tokens, ["CzET4vdadNUFQ5JU"]);
  assert.ok(!net.asked.some((url) => url.includes("/search/tracks")));
});

test("TIDAL accepts the link's own recording when its length is unknown and keeps a failure if no other code answers", async () => {
  const song: Metadata = { title: "Never Gonna Give You Up", artist: "Rick Astley", type: "track", isrc: "GBARL9300135" };
  const lookup = (metadata: Metadata, page: Answer) => {
    const net = internet([[TIDAL_ISRC, page], ["https://api.deezer.com/search/track", JSON.stringify({ data: [] })]]);
    return lookFor("tidal", metadata, new Apis(net.fetch, "US"));
  };
  const copies = fixture("tidal-tracks-isrc.json");
  assert.deepEqual(await lookup(song, copies), { kind: "found", url: "https://tidal.com/browse/track/491206012" });
  assert.deepEqual(await lookup({ ...song, lengthMs: 300_000 }, copies), { kind: "missing" });
  assert.deepEqual(await lookup(song, "unreachable"), { kind: "failed" });
});

test("a recording TIDAL doesn't have under one ISRC is looked up under the next", async () => {
  const net = internet([
    spotifyTrackPage,
    ["https://api.deezer.com/search/track", fixture("deezer-search-track-isrc.json")],
    [TIDAL_ISRC, JSON.stringify({ items: [], totalNumberOfItems: 0 })],
    // The 2022 remaster, the same song as long, under its own ISRC.
    ["https://api.tidal.com/v1/tracks?isrc=GB5KW2103369", fixture("tidal-tracks-isrc.json")],
  ]);
  assert.deepEqual(await run(TRACK, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/track/491206012" });
});

test("a song on a compilation under Deezer's first code opens the most played copy on TIDAL", async () => {
  // What Deezer and TIDAL answered from Argentina on 2026-11-30, trimmed. Deezer's first song is on a compilation, whose code
  // TIDAL has only that compilation under; the next code has the song on its own album, played twice as much. Deezer's two
  // other songs by the name are another artist's and a remix, so no third code is asked.
  const net = internet([
    spotifyTrackPage,
    ["https://api.deezer.com/search/track", fixture("deezer-search-track-isrc-argentina.json")],
    ["https://api.tidal.com/v1/tracks?isrc=GBARL0600786&", fixture("tidal-tracks-isrc-compilation.json")],
    [TIDAL_ISRC, fixture("tidal-tracks-isrc.json")],
    ["https://api.tidal.com/v1/tracks?isrc=", JSON.stringify({ items: [], totalNumberOfItems: 0 })],
  ]);
  assert.deepEqual(await run(TRACK, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/track/491206012" });
  assert.deepEqual(
    net.asked.filter(toTidal).map((url) => new URL(url).searchParams.get("isrc")).sort(),
    ["GBARL0600786", "GBARL9300135"],
  );
});

test("a TIDAL lookup that fails as a bug, not as the network, fails the whole lookup", async () => {
  const net = internet([
    spotifyTrackPage,
    ["https://api.deezer.com/search/track", fixture("deezer-search-track-isrc.json")],
    [TIDAL_ISRC, () => {
      throw new TypeError("a bug");
    }],
    ["https://api.tidal.com/v1/tracks?isrc=", fixture("tidal-tracks-isrc.json")],
  ]);
  await assert.rejects(run(TRACK, "tidal", net), TypeError);
});

test("a song Deezer or TIDAL doesn't know opens TIDAL's search", async () => {
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Never%20Gonna%20Give%20You%20Up%20Rick%20Astley" };
  const noDeezer = internet([spotifyTrackPage, ["https://api.deezer.com/search/track", JSON.stringify({ data: [], total: 0 })]]);
  assert.deepEqual(await run(TRACK, "tidal", noDeezer), search);
  const noTidal = internet([
    spotifyTrackPage,
    ["https://api.deezer.com/search/track", fixture("deezer-search-track-isrc.json")],
    ["https://api.tidal.com/v1/tracks?isrc=", JSON.stringify({ items: [], totalNumberOfItems: 0 })],
  ]);
  assert.deepEqual(await run(TRACK, "tidal", noTidal), search);
  // Deezer busy is no answer, so the link stays where it was.
  const busy = internet([spotifyTrackPage, ["https://api.deezer.com/search/track", JSON.stringify({ error: { type: "Exception" } })]]);
  assert.deepEqual(await run(TRACK, "tidal", busy), { kind: "leave" });
});

test("an album on TIDAL is found by the barcode Deezer gives", async () => {
  const net = internet([
    [ALBUM_EMBED, fixture("spotify-embed-album.html")],
    ["https://api.deezer.com/search/album", fixture("deezer-search-album.json")],
    ["https://api.deezer.com/album/302127", fixture("deezer-album.json")],
    ["https://api.tidal.com/v1/albums?upc=724384960650&countryCode=US", fixture("tidal-albums-upc.json")],
  ]);
  assert.deepEqual(await run(ALBUM, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/album/1550545" });
});

test("a TIDAL code with nothing behind it is skipped, and nothing found opens TIDAL's search", async () => {
  // Deezer rows with no artist, no ISRC or no barcode, codes with spaces around them, and TIDAL copies credited to someone else.
  const song = (title: string, artist: string, isrc: string) => ({ title, artist: { name: artist }, isrc });
  const copy = (id: number, title: string, artist: string, popularity: number) =>
    ({ id, title, artists: [{ id: id * 10, name: artist }], popularity, duration: 213 });
  const songs = (rows: object[], copies: object[]) =>
    internet([
      spotifyTrackPage,
      [ARTIST_EMBED, fixture("spotify-embed-artist.html")],
      ["https://api.deezer.com/search/track", JSON.stringify({ data: rows })],
      ["https://api.deezer.com/search/artist", JSON.stringify({ data: [] })],
      ["https://api.tidal.com/v1/tracks?isrc=X1&", JSON.stringify({ items: copies })],
      MUSICBRAINZ_NOBODY,
    ]);
  const rows = [
    { title: "Never Gonna Give You Up", isrc: "X0" },
    song("Never Gonna Give You Up", "Rick Astley", ""),
    song("Never Gonna Give You Up", "Rick Astley", " X1 "),
  ];
  const copies = [copy(10, "Never Gonna Give You Up", "Other", 50), copy(9, "Never Gonna Give You Up", "Rick Astley", 1)];
  const net = songs(rows, copies);
  assert.deepEqual(await run(TRACK, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/track/9" });
  assert.deepEqual(net.asked.filter(toTidal).map((url) => new URL(url).searchParams.get("isrc")), ["X1"]);
  // The most played copy is credited to someone else, so the artist is taken from the next.
  assert.deepEqual(await run(ARTIST, "tidal", songs(rows, copies)), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/90" });
  // Nobody of that name on TIDAL's copies, or no song of theirs on Deezer: TIDAL's search.
  const somebody = [copy(11, "Never Gonna Give You Up", "Somebody", 1)];
  assert.deepEqual(await run(TRACK, "tidal", songs(rows, somebody)), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Never%20Gonna%20Give%20You%20Up%20Rick%20Astley" });
  assert.deepEqual(await run(ARTIST, "tidal", songs(rows, somebody)), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Rick%20Astley" });
  assert.deepEqual(await run(ARTIST, "tidal", songs([rows[0]!], copies)), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Rick%20Astley" });
  // Albums the same way, by barcode.
  const albums = (named: object[]) => {
    const net = internet([
      [ALBUM_EMBED, fixture("spotify-embed-album.html")],
      ["https://api.deezer.com/search/album", JSON.stringify({ data: named })],
      ["https://api.deezer.com/album/1", JSON.stringify({ id: 1, upc: "" })],
      ["https://api.deezer.com/album/2", JSON.stringify({ id: 2, upc: " 123\n" })],
      ["https://api.tidal.com/v1/albums?upc=123&", JSON.stringify({ items: [
        { id: 7, title: "Other Record", artists: [{ name: "Daft Punk" }] },
        { id: 8, title: "Discovery", artists: [{ name: "Daft Punk" }] },
      ] })],
    ]);
    return net;
  };
  const discovery = (id: number) => ({ id, title: "Discovery", artist: { name: "Daft Punk" } });
  const found = albums([{ id: 0, title: "Discovery" }, discovery(1), discovery(2)]);
  assert.deepEqual(await run(ALBUM, "tidal", found), { kind: "go", how: "exact", url: "https://tidal.com/browse/album/8" });
  assert.ok(!found.asked.some((url) => url.startsWith("https://api.deezer.com/album/0")));
  assert.deepEqual(await run(ALBUM, "tidal", albums([discovery(1)])), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Discovery%20Daft%20Punk" });
});

test("an album Deezer no longer has is passed over, and none left is none there", async () => {
  // Deezer's search still lists albums taken down, whose pages answer "no data" (code 800, 2026-11-30).
  const gone = fixture("deezer-album-gone.json");
  const net = internet([
    [ALBUM_EMBED, fixture("spotify-embed-album.html")],
    ["https://api.deezer.com/search/album", JSON.stringify({ data: [
      { id: 9, title: "Discovery", artist: { name: "Daft Punk" } },
      { id: 302127, title: "Discovery", artist: { name: "Daft Punk" } },
    ] })],
    ["https://api.deezer.com/album/9", gone],
    ["https://api.deezer.com/album/302127", gone],
  ]);
  // None left on Deezer is an answer, that it isn't there, so TIDAL's search opens, not the link as it is.
  assert.deepEqual(await run(ALBUM, "tidal", net), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Discovery%20Daft%20Punk" });
  assert.ok(!net.asked.some(toTidal));
});

test("one TIDAL code that fails is passed over for the next, and none found then is no answer", async () => {
  const albumFound = { kind: "go", how: "exact", url: "https://tidal.com/browse/album/1550545" };
  const songFound = { kind: "go", how: "exact", url: "https://tidal.com/browse/track/491206012" };
  // Deezer's search still lists an album taken down, whose page answers "no data" (2026-11-30).
  const albums = (firstPage: string) =>
    internet([
      [ALBUM_EMBED, fixture("spotify-embed-album.html")],
      ["https://api.deezer.com/search/album", JSON.stringify({ data: [
        { id: 9, title: "Discovery", artist: { name: "Daft Punk" } },
        { id: 302127, title: "Discovery", artist: { name: "Daft Punk" } },
      ] })],
      ["https://api.deezer.com/album/9", firstPage],
      ["https://api.deezer.com/album/302127", fixture("deezer-album.json")],
      ["https://api.tidal.com/v1/albums?upc=724384960650&countryCode=US", fixture("tidal-albums-upc.json")],
    ]);
  assert.deepEqual(await run(ALBUM, "tidal", albums(fixture("deezer-album-gone.json"))), albumFound);
  // Deezer failing for one album page in another way, as it answers a bad request (2026-11-30), passes it over too.
  const odd = fixture("deezer-bad-request.json");
  assert.deepEqual(await run(ALBUM, "tidal", albums(odd)), albumFound);
  // Deezer over its quota, or busy, would fail the rest too: the lookup fails, though the next album was found.
  for (const code of [4, 700]) {
    const busy = albums(JSON.stringify({ error: { type: "Exception", message: "Quota limit exceeded", code } }));
    assert.deepEqual(await run(ALBUM, "tidal", busy), { kind: "leave" });
  }
  // TIDAL failing for the likeliest ISRC, or answering a page that isn't JSON, the next is asked, and found.
  const songs = (first: Answer, second: Answer) =>
    internet([
      spotifyTrackPage,
      ["https://api.deezer.com/search/track", fixture("deezer-search-track-isrc.json")],
      [TIDAL_ISRC, first],
      ["https://api.tidal.com/v1/tracks?isrc=GB5KW2103369", second],
      ["https://api.tidal.com/v1/tracks?isrc=", JSON.stringify({ items: [], totalNumberOfItems: 0 })],
    ]);
  assert.deepEqual(await run(TRACK, "tidal", songs({ status: 503 }, fixture("tidal-tracks-isrc.json"))), songFound);
  assert.deepEqual(await run(TRACK, "tidal", songs("<html>Busy</html>", fixture("tidal-tracks-isrc.json"))), songFound);
  // None found after one failed is no answer, not "not there", as the one that failed may have been it.
  assert.deepEqual(await run(TRACK, "tidal", songs({ status: 503 }, { status: 503 })), { kind: "leave" });
});

/**
 * Made up: a song whose songs on Deezer are under [codes], the likeliest first, each answered on TIDAL with [copies] after
 * [ms] on the test's clock, or never.
 */
function paperLanterns(codes: [isrc: string, copies: string, ms: number | "hangs"][], seconds = (_isrc: string): number => 208): Internet {
  const net = internet([
    [TRACK_EMBED, spotifyEmbed("Paper Lanterns", "The Quiet Harbor", 208_000)],
    [
      "https://api.deezer.com/search/track",
      JSON.stringify({ data: codes.map(([isrc]) => ({ title: "Paper Lanterns", artist: { name: "The Quiet Harbor" }, isrc, duration: seconds(isrc) })) }),
    ],
    ...codes.map(([isrc, copies]): [string, string] => [`https://api.tidal.com/v1/tracks?isrc=${isrc}&`, copies]),
  ]);
  const fetch: Fetcher = async (url, init) => {
    const wait = codes.find(([isrc]) => url.startsWith(`https://api.tidal.com/v1/tracks?isrc=${isrc}&`))?.[2] ?? 0;
    if (wait === "hangs") return new Promise(() => {});
    await new Promise((resolve) => setTimeout(resolve, wait));
    return net.fetch(url, init);
  };
  return { fetch, asked: net.asked };
}

/** TIDAL's answer of one copy of Paper Lanterns, played [popularity], [seconds] long. */
function tidalCopy(id: number, popularity: number, seconds = 208): string {
  return JSON.stringify({ items: [{ id, title: "Paper Lanterns", artists: [{ name: "The Quiet Harbor" }], duration: seconds, popularity }] });
}

const NO_TIDAL_COPY = JSON.stringify({ items: [] });

/** What TIDAL is chosen for TRACK with [net], on a made-up clock moved on 10 ms at a time, and when, on that clock. */
async function onClock(t: TestContext, net: Internet): Promise<{ decision: Decision; ms: number }> {
  const { answer, ms } = await clocked(t, () => run(TRACK, "tidal", net));
  return { decision: answer, ms };
}

/**
 * Made-up clocks for a test: timers and performance.now() start at 0, Date.now() at a time of day far from it, as on a
 * computer, and all go on only by [tick], a millisecond at a time. The time of day can also be moved on its own by
 * [moveWall], as a computer's clock can be set, while the timers and performance.now() go on as before.
 */
function madeUpClocks(t: TestContext): { tick: (ms: number) => void; moveWall: (ms: number) => void; now: () => number } {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let steady = 0;
  // Wed, 21 Oct 2026 07:28:00 GMT.
  let wallAhead = 1_792_567_680_000;
  t.mock.method(performance, "now", () => steady);
  t.mock.method(Date, "now", () => steady + wallAhead);
  return {
    tick: (ms) => {
      for (let step = 0; step < ms; step++) {
        steady += 1;
        t.mock.timers.tick(1);
      }
    },
    moveWall: (ms) => {
      wallAhead += ms;
    },
    now: () => steady,
  };
}

/**
 * What [ask] answers on made-up clocks moved on 10 ms at a time, and when, on them. [atStart] runs as soon as [ask]
 * has started, before the clocks move, as to set the time of day.
 */
async function clocked<T>(
  t: TestContext,
  ask: () => Promise<T>,
  atStart: (clocks: ReturnType<typeof madeUpClocks>) => void = () => {},
): Promise<{ answer: T; ms: number }> {
  const clocks = madeUpClocks(t);
  let answered = false;
  const answer = ask().finally(() => {
    answered = true;
  });
  atStart(clocks);
  for (let ms = 0; ; ms += 10) {
    await new Promise((resolve) => setImmediate(resolve));
    if (answered) return { answer: await answer, ms };
    clocks.tick(10);
  }
}

const track = (id: number): Decision => ({ kind: "go", how: "exact", url: `https://tidal.com/browse/track/${id}` });

test("a song whose only TIDAL code answers late is found within the lookup's own time", async (t) => {
  // A slow network: the one code answers after half the lookup's time.
  const { decision } = await onClock(t, paperLanterns([["QZ0000000001", tidalCopy(1, 50), 3_000]]));
  assert.deepEqual(decision, track(1));
});

test("the likeliest TIDAL code answering late is waited for while the others find nothing", async (t) => {
  const net = paperLanterns([
    ["QZ0000000001", tidalCopy(1, 50), 3_000],
    ["QZ0000000002", NO_TIDAL_COPY, 0],
    ["QZ0000000003", NO_TIDAL_COPY, 0],
  ]);
  assert.deepEqual((await onClock(t, net)).decision, track(1));
});

test("the song's own copy found soon after a compilation's opens over it", async (t) => {
  // The next code finds a compilation's copy at once; the likeliest, the song's own album, a second later.
  const net = paperLanterns([
    ["QZ0000000001", tidalCopy(1, 70), 1_000],
    ["QZ0000000002", tidalCopy(2, 20), 0],
  ]);
  assert.deepEqual((await onClock(t, net)).decision, track(1));
});

test("a more played copy found under a later TIDAL code wins over the likeliest code's own, found sooner", async (t) => {
  const net = paperLanterns([
    ["QZ0000000001", tidalCopy(1, 20), 0],
    ["QZ0000000002", tidalCopy(2, 80), 200],
  ]);
  assert.deepEqual((await onClock(t, net)).decision, track(2));
});

test("a TIDAL code that hangs is passed over for the copy the others found, once half the lookup's time has passed", async (t) => {
  // The next code's lookup hangs, as on a slow network, past the whole lookup's time limit.
  const { decision, ms } = await onClock(t, paperLanterns([["QZ0000000001", tidalCopy(1, 50), 0], ["QZ0000000002", NO_TIDAL_COPY, "hangs"]]));
  assert.deepEqual(decision, track(1));
  // Half the lookup's time, 2.5 s, and not on to its last call at 4.5 s.
  assert.ok(ms >= 2_500 && ms < 4_500, `decided at ${ms} ms`);
});

test("the TIDAL code of Deezer's song as long as the link is asked, though Deezer lists it after more than are asked", async () => {
  // Deezer lists three songs of the name of another length first, as live takes, each on TIDAL in a more played copy.
  const others = [1, 2, 3].map((id): [string, string, number] => [`QZ000000000${id}`, tidalCopy(id, 90, 260), 0]);
  const net = paperLanterns([...others, ["QZ0000000004", tidalCopy(4, 10), 0]], (isrc) => (isrc === "QZ0000000004" ? 208 : 260));
  assert.deepEqual(await run(TRACK, "tidal", net), track(4));
});

test("an album whose TIDAL barcode lookup fails, with none found for the next, is no answer", async () => {
  // TIDAL failing for the likeliest album's barcode: it may have been the album, so it's not "not on TIDAL".
  const album = { title: "Harbor Lights", artist: { name: "The Quiet Harbor" } };
  const net = internet([
    [ALBUM_EMBED, spotifyAlbumEmbed("Harbor Lights", "The Quiet Harbor")],
    ["https://api.deezer.com/search/album", JSON.stringify({ data: [{ id: 1, ...album }, { id: 2, ...album }] })],
    ["https://api.deezer.com/album/1", JSON.stringify({ id: 1, upc: "0000000000001" })],
    ["https://api.deezer.com/album/2", JSON.stringify({ id: 2, upc: "0000000000002" })],
    ["https://api.tidal.com/v1/albums?upc=0000000000001&", { status: 503 }],
    ["https://api.tidal.com/v1/albums?upc=0000000000002&", JSON.stringify({ items: [] })],
  ]);
  assert.deepEqual(await run(ALBUM, "tidal", net), { kind: "leave" });
});

test("a copy found after half the lookup's time opens before its limit, though another TIDAL code hangs", async (t) => {
  // Found at 3 s of a 5 s lookup: half the lookup's time more would be past its limit, so the last call, at 4.5 s, cuts.
  const { decision, ms } = await onClock(t, paperLanterns([["QZ0000000001", tidalCopy(1, 50), 3_000], ["QZ0000000002", NO_TIDAL_COPY, "hangs"]]));
  assert.deepEqual(decision, track(1));
  assert.ok(ms >= 4_500 && ms < 5_000, `decided at ${ms} ms`);
});

test("a copy first found after the lookup's last call opens at once, though another TIDAL code hangs", async (t) => {
  // Found at 4.75 s of a 5 s lookup, past its last call at 4.5 s.
  const { decision, ms } = await onClock(t, paperLanterns([["QZ0000000001", tidalCopy(1, 50), 4_750], ["QZ0000000002", NO_TIDAL_COPY, "hangs"]]));
  assert.deepEqual(decision, track(1));
  assert.ok(ms < 4_800, `decided at ${ms} ms`);
});

test("a song lookup's last call is kept on a steady clock when the computer's clock is set back", async (t) => {
  // Set back 10 s at 1 s: a copy found at 3 s, with another code hanging, still opens by the last call at 4.5 s, not
  // past the lookup's limit.
  const back = await clocked(
    t,
    () => run(TRACK, "tidal", paperLanterns([["QZ0000000001", tidalCopy(1, 50), 3_000], ["QZ0000000002", NO_TIDAL_COPY, "hangs"]])),
    (clocks) => setTimeout(() => clocks.moveWall(-10_000), 1_000),
  );
  assert.deepEqual(back.answer, track(1));
  assert.ok(back.ms >= 4_500 && back.ms < 5_000, `decided at ${back.ms} ms`);
});

test("a song lookup's last call is kept on a steady clock when the computer's clock is set ahead", async (t) => {
  // Set on 10 s at 50 ms: a more played copy found 0.2 s after the first is still waited for.
  const ahead = await clocked(
    t,
    () => run(TRACK, "tidal", paperLanterns([["QZ0000000001", tidalCopy(1, 20), 100], ["QZ0000000002", tidalCopy(2, 80), 300]])),
    (clocks) => setTimeout(() => clocks.moveWall(10_000), 50),
  );
  assert.deepEqual(ahead.answer, track(2));
});

test("a lookup given its own time gives TIDAL's codes half of that time, not half the usual time", async (t) => {
  // A 2 s lookup: a more played copy found 1.5 s in is past its half, though within half of the usual 5 s.
  const net = paperLanterns([
    ["QZ0000000001", tidalCopy(1, 20), 0],
    ["QZ0000000002", tidalCopy(2, 80), 1_500],
  ]);
  const { answer } = await clocked(t, () => lookFor("tidal", PAPER_LANTERNS, new Apis(net.fetch, "US"), 2_000));
  assert.deepEqual(answer, { kind: "found", url: "https://tidal.com/browse/track/1" });
});

test("a lookup given its own time takes its last call from that time, not from the usual time", async (t) => {
  // A 2 s lookup: a copy found 1.5 s in, beside a code that hangs, is cut off at its last call, 1.8 s, not at 2.5 s, past its limit.
  const net = paperLanterns([["QZ0000000001", tidalCopy(1, 50), 1_500], ["QZ0000000002", NO_TIDAL_COPY, "hangs"]]);
  const { answer, ms } = await clocked(t, () => lookFor("tidal", PAPER_LANTERNS, new Apis(net.fetch, "US"), 2_000));
  assert.deepEqual(answer, { kind: "found", url: "https://tidal.com/browse/track/1" });
  assert.ok(ms >= 1_800 && ms < 2_000, `found at ${ms} ms`);
});

const PAPER_LANTERNS: Metadata = { title: "Paper Lanterns", artist: "The Quiet Harbor", type: "track", lengthMs: 208_000 };

// The direct code fails, Deezer lists the band and a namesake, and the band's code finds nothing.
// Each step would start another request if it finished before the lookup's deadline.
const backInBlack: Metadata = { title: "Back In Black", artist: "AC/DC", type: "track", isrc: "OWN" };
const releases = JSON.stringify({ data: [
  { title: backInBlack.title, artist: { name: "AC/DC" }, isrc: "BAND" },
  { title: backInBlack.title, artist: { name: "DC" }, isrc: "OTHER" },
] });
const direct = "https://api.tidal.com/v1/tracks?isrc=OWN&";
const search = "https://api.deezer.com/search/track";
const band = "https://api.tidal.com/v1/tracks?isrc=BAND&";

for (const [step, target, pending, answer] of [
  ["the link's ISRC fails", "tidal", direct, "unreachable"],
  ["Deezer lists other releases", "tidal", search, releases],
  ["the band's ISRC finds nothing", "tidal", band, NO_TIDAL_COPY],
  ["ListenBrainz lists Spotify songs", "spotify", "https://labs.api.listenbrainz.org/", JSON.stringify([{ spotify_track_ids: ["123"] }])],
  ["SoundCloud lists its scripts", "soundcloud", "https://soundcloud.com/", '<script crossorigin src="https://a-v2.sndcdn.com/assets/app.js"></script>'],
] as const) {
  test(`a song lookup asks nothing more when ${step} after its deadline`, async (t) => {
    const wait = held();
    const net = internet([
      [pending, wait.route],
      [direct, "unreachable"],
      [search, releases],
      [band, NO_TIDAL_COPY],
      ["https://api.tidal.com/v1/tracks?isrc=OTHER&", NO_TIDAL_COPY],
    ]);
    // Let the answer come back even after cancellation, so a late reply can't start another request.
    let signal: AbortSignal | undefined;
    const fetch: Fetcher = (url, init) => {
      if (!url.startsWith(pending)) return net.fetch(url, init);
      signal = init?.signal;
      return net.fetch(url);
    };
    const { answer: match } = await clocked(t, () => lookFor(target, backInBlack, new Apis(fetch, "US"), 100));
    assert.deepEqual(match, { kind: "failed" });
    assert.ok(wait.asked());
    const before = [...net.asked];
    wait.give(answer);
    await settled();
    assert.deepEqual(net.asked, before);
    assert.equal(signal?.aborted, true);
  });
}

test("a TIDAL code that hangs while the others find nothing is no answer", async (t) => {
  // The one that hung may have been the song, so it's not "not on TIDAL".
  const net = paperLanterns([["QZ0000000001", NO_TIDAL_COPY, 0], ["QZ0000000002", NO_TIDAL_COPY, "hangs"]]);
  assert.deepEqual((await onClock(t, net)).decision, { kind: "leave" });
});

test("an artist on TIDAL is found through one of their songs", async () => {
  const net = internet([
    [ARTIST_EMBED, fixture("spotify-embed-artist.html")],
    ["https://api.deezer.com/search/track?q=Rick+Astley", fixture("deezer-search-track-isrc.json")],
    ["https://api.deezer.com/search/artist?q=Rick+Astley", fixture("deezer-search-artist-rick-astley.json")],
    [TIDAL_ISRC, fixture("tidal-tracks-isrc.json")],
  ]);
  assert.deepEqual(await run(ARTIST, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/1798" });
});

test("an artist none of whose songs Deezer finds by the name is found by their own most played", async () => {
  // What Deezer and TIDAL answered for "Can" on 2026-11-30, trimmed: Deezer's 10 songs by the name are others',
  // and its artist search has two of the name, "CAN" with 32,304 fans and "Can" with 61. One alone opens, its fans untold.
  const can = (artists: string, top: string) =>
    internet([
      [ARTIST_EMBED, fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "Can")],
      ["https://api.deezer.com/search/track?q=Can", fixture("deezer-search-track-can.json")],
      ["https://api.deezer.com/search/artist?q=Can", artists],
      ["https://api.deezer.com/artist/2344/top?limit=1", top],
      ["https://api.deezer.com/artist/2344", JSON.stringify({ id: 2344, name: "CAN", type: "artist" })],
      ["https://api.deezer.com/artist/10671621", JSON.stringify({ data: [], total: 0 })],
      ["https://api.deezer.com/track/75457546", fixture("deezer-track-can.json")],
      ["https://api.tidal.com/v1/tracks?isrc=DEX170420804&limit=100&countryCode=US", fixture("tidal-tracks-isrc-can.json")],
      MUSICBRAINZ_NOBODY,
    ]);
  const oneCan = JSON.stringify({ data: [{ id: 196, name: "The Cranberries" }, { id: 2344, name: "CAN" }], total: 2 });
  const found = can(oneCan, fixture("deezer-artist-top-can.json"));
  assert.deepEqual(await run(ARTIST, "tidal", found), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/3544811" });
  // Two artists of the name: CAN, with over 500 times the fans of the other, is the one.
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Can" };
  const two = can(fixture("deezer-search-artist-can.json"), fixture("deezer-artist-top-can.json"));
  assert.deepEqual(await run(ARTIST, "tidal", two), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/3544811" });
  assert.ok(two.asked.some((url) => url.startsWith("https://api.deezer.com/artist/2344/top?limit=1")));
  assert.ok(!two.asked.some((url) => url.startsWith("https://api.deezer.com/artist/10671621")));
  // The link names which: Deezer's own link to CAN finds them, with no search by the name.
  const linked = can(fixture("deezer-search-artist-can.json"), fixture("deezer-artist-top-can.json"));
  const exact = { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/3544811" };
  assert.deepEqual(await run("https://www.deezer.com/artist/2344", "tidal", linked), exact);
  assert.ok(!linked.asked.some((url) => new URL(url).pathname.startsWith("/search/")));
  // No artist of that name on Deezer, or none of their songs: TIDAL's search, with nothing more asked.
  const noSongs = can(oneCan, JSON.stringify({ data: [], total: 0 }));
  assert.deepEqual(await run("https://www.deezer.com/artist/2344", "tidal", noSongs), { ...search, url: "https://listen.tidal.com/search?q=CAN" });
  const nobody = can(JSON.stringify({ data: [{ id: 196, name: "The Cranberries" }], total: 1 }), "");
  assert.deepEqual(await run(ARTIST, "tidal", nobody), search);
  assert.ok(!nobody.asked.some((url) => new URL(url).pathname.endsWith("/top") || toTidal(url)));
});

/**
 * What Deezer and TIDAL answered for the band Low (Deezer's 4377, TIDAL's 19151) on 2026-11-30, trimmed: Low's own
 * two songs taken out of the song search and another Low (15067435, with 66 fans) listed first in the [artists]
 * search, as Deezer answered when a reviewer asked.
 */
function low(artists = fixture("deezer-search-artist-low.json")): Internet {
  return internet([
    [ARTIST_EMBED, fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "Low")],
    ["https://api.deezer.com/search/track?q=Low", fixture("deezer-search-track-low.json")],
    ["https://api.deezer.com/search/artist?q=Low", artists],
    ["https://api.deezer.com/artist/4377/top?limit=1", fixture("deezer-artist-top-low.json")],
    ["https://api.deezer.com/artist/4377", JSON.stringify({ id: 4377, name: "Low", nb_fan: 22813, type: "artist" })],
    ["https://api.deezer.com/track/1928552717", fixture("deezer-track-low.json")],
    ["https://api.deezer.com/artist/15067435/top?limit=1", fixture("deezer-artist-top-low-namesake.json")],
    ["https://api.deezer.com/track/4008642241", fixture("deezer-track-low-namesake.json")],
    ["https://api.tidal.com/v1/tracks?isrc=QM24S2204917&", fixture("tidal-tracks-isrc-low.json")],
    ["https://api.tidal.com/v1/tracks?isrc=USUM72505123&", fixture("tidal-tracks-isrc-low-namesake.json")],
  ]);
}

test("an artist named like others on Deezer is the one with far the most fans", async () => {
  // The band, with 22,813 fans, against 66, 2 and 1, though another Low is listed first.
  const net = low();
  assert.deepEqual(await run(ARTIST, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/19151" });
  assert.ok(net.asked.some((url) => url.startsWith("https://api.deezer.com/artist/4377/top?limit=1")));
  assert.ok(!net.asked.some((url) => url.startsWith("https://api.deezer.com/artist/15067435")));
});

test("Yello is found among three artists of the name", async () => {
  // What Deezer and TIDAL answered for "Yello" on 2026-11-30, trimmed: none of Deezer's 10 songs by the name is
  // theirs, and its artist search has three Yellos, with 46,509, 20 and 26 fans.
  const net = internet([
    [ARTIST_EMBED, fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "Yello")],
    ["https://api.deezer.com/search/track?q=Yello", fixture("deezer-search-track-yello.json")],
    ["https://api.deezer.com/search/artist?q=Yello", fixture("deezer-search-artist-yello.json")],
    ["https://api.deezer.com/artist/3353/top?limit=1", fixture("deezer-artist-top-yello.json")],
    ["https://api.deezer.com/track/131741644", fixture("deezer-track-yello.json")],
    ["https://api.tidal.com/v1/tracks?isrc=DEUM70500258&", fixture("tidal-tracks-isrc-yello.json")],
  ]);
  assert.deepEqual(await run(ARTIST, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/71663554" });
});

test("an artist with fewer than a hundred times the fans of another of the name is searched for", async () => {
  // Made up: two of the name, the one listed second with more fans, and TIDAL's 100 for the one with more.
  const harbor = (fans: unknown[]) =>
    internet([
      [ARTIST_EMBED, fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "The Quiet Harbor")],
      ["https://api.deezer.com/search/track?q=The+Quiet+Harbor", JSON.stringify({ data: [], total: 0 })],
      [
        "https://api.deezer.com/search/artist?q=The+Quiet+Harbor",
        JSON.stringify({
          data: [
            { id: 1, name: "The Quiet Harbor", ...(fans[1] === undefined ? {} : { nb_fan: fans[1] }) },
            { id: 2, name: "The Quiet Harbor", nb_fan: fans[0] },
          ],
        }),
      ],
      ["https://api.deezer.com/artist/2/top?limit=1", JSON.stringify({ data: [{ id: 20, title: "Tide" }] })],
      ["https://api.deezer.com/track/20", JSON.stringify({ id: 20, title: "Tide", isrc: "QZHARBOR0001" })],
      [
        "https://api.tidal.com/v1/tracks?isrc=QZHARBOR0001&",
        JSON.stringify({ items: [{ id: 200, title: "Tide", isrc: "QZHARBOR0001", artists: [{ id: 100, name: "The Quiet Harbor" }] }] }),
      ],
      MUSICBRAINZ_NOBODY,
    ]);
  const exact = { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/100" };
  assert.deepEqual(await run(ARTIST, "tidal", harbor([10000, 100])), exact);
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=The%20Quiet%20Harbor" };
  // 149 is under 100 times 1.5, as the app reads it too.
  for (const fans of [[9999, 100], [9900, 100], [0, 0], [10000, null], ["many", 1], [10000, undefined], [149, 1.5]]) {
    const net = harbor(fans);
    assert.deepEqual(await run(ARTIST, "tidal", net), search, `${fans[0]} against ${fans[1]}`);
    assert.ok(!net.asked.some((url) => new URL(url).pathname.endsWith("/top") || toTidal(url)), `${fans[0]} against ${fans[1]}`);
  }
});

test("a Deezer artist link finds its own artist on TIDAL though another of the name is listed first", async () => {
  const net = low();
  assert.deepEqual(await run("https://www.deezer.com/en/artist/4377", "tidal", net), {
    kind: "go",
    how: "exact",
    url: "https://tidal.com/browse/artist/19151",
  });
  assert.deepEqual(
    net.asked.map((url) => new URL(url).pathname),
    ["/artist/4377", "/artist/4377/top", "/track/1928552717", "/v1/tracks"],
  );
});

test("a Deezer artist with no most played songs is found by their first album's song", async () => {
  // What Deezer and TIDAL answered for Low from Argentina on 2026-11-30, trimmed: no most played songs, though the albums
  // were all there. TIDAL credits the first album's first song to the band.
  const lowWithAlbums = (albums: string) =>
    internet([
      ["https://api.deezer.com/artist/4377/top?limit=1", JSON.stringify({ data: [], total: 0 })],
      ["https://api.deezer.com/artist/4377/albums?limit=1", albums],
      ["https://api.deezer.com/artist/4377", JSON.stringify({ id: 4377, name: "Low", nb_fan: 22813, type: "artist" })],
      ["https://api.deezer.com/album/231399652/tracks?limit=1", fixture("deezer-album-tracks-low.json")],
      ["https://api.tidal.com/v1/tracks?isrc=USSUB2143501&", fixture("tidal-tracks-isrc-low-newest.json")],
    ]);
  const net = lowWithAlbums(fixture("deezer-artist-albums-low.json"));
  assert.deepEqual(await run("https://www.deezer.com/artist/4377", "tidal", net), {
    kind: "go",
    how: "exact",
    url: "https://tidal.com/browse/artist/19151",
  });
  assert.deepEqual(
    net.asked.map((url) => new URL(url).pathname),
    ["/artist/4377", "/artist/4377/top", "/artist/4377/albums", "/album/231399652/tracks", "/v1/tracks"],
  );
  // No album either: TIDAL's search, with TIDAL not asked.
  const none = lowWithAlbums(JSON.stringify({ data: [], total: 0 }));
  assert.deepEqual(await run("https://www.deezer.com/artist/4377", "tidal", none), {
    kind: "go",
    how: "search",
    url: "https://listen.tidal.com/search?q=Low",
  });
  assert.ok(!none.asked.some(toTidal));
});

test("a less known artist's song first in Deezer's song search doesn't decide the artist", async () => {
  // What Deezer and TIDAL answered for Low on 2026-12-06, trimmed: the song search had the band's "Just Like Christmas"
  // and, after it, a song by another Low with 2 fans, here moved ahead of it. TIDAL credits that song to another Low.
  const namesakeFirst = fixture("deezer-search-track-low-namesake-first.json");
  const withoutSongsOf = (id: number) => {
    const all = JSON.parse(namesakeFirst) as { data: { artist: { id: number } }[] };
    return JSON.stringify({ data: all.data.filter((song) => song.artist.id !== id) });
  };
  const net = (songs: string, artists = fixture("deezer-search-artist-low.json")) =>
    internet([
      [ARTIST_EMBED, fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "Low")],
      ["https://api.deezer.com/search/track?q=Low", songs],
      ["https://api.deezer.com/search/artist?q=Low", artists],
      ["https://api.deezer.com/artist/4377/top?limit=1", fixture("deezer-artist-top-low.json")],
      ["https://api.deezer.com/track/1928552717", fixture("deezer-track-low.json")],
      ["https://api.tidal.com/v1/tracks?isrc=QM24S2204917&", fixture("tidal-tracks-isrc-low.json")],
      ["https://api.tidal.com/v1/tracks?isrc=USI4R0401462&", fixture("tidal-tracks-isrc-low-christmas.json")],
      ["https://api.tidal.com/v1/tracks?isrc=USANG2638828&", fixture("tidal-tracks-isrc-low-namesake-song.json")],
      MUSICBRAINZ_NOBODY,
    ]);
  const isrcsAsked = (asked: string[]) => asked.filter(toTidal).map((url) => new URL(url).searchParams.get("isrc"));
  const band = { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/19151" };
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Low" };
  // The band has far the most fans, so their own song in the search gives the code, with nothing more asked of Deezer.
  const first = net(namesakeFirst);
  assert.deepEqual(await run(ARTIST, "tidal", first), band);
  assert.deepEqual(isrcsAsked(first.asked), ["USI4R0401462"]);
  assert.ok(!first.asked.some((url) => new URL(url).pathname.endsWith("/top")));
  // Without the band's song there, their most played, not the other Low's song.
  const noBandSong = net(withoutSongsOf(4377));
  assert.deepEqual(await run(ARTIST, "tidal", noBandSong), band);
  assert.deepEqual(isrcsAsked(noBandSong.asked), ["QM24S2204917"]);
  // Fans too close to tell: TIDAL's search, though Deezer found a song of the name.
  const close = JSON.stringify({ data: [{ id: 4377, name: "Low", nb_fan: 22813 }, { id: 413552201, name: "Low", nb_fan: 2000 }] });
  const tooClose = net(namesakeFirst, close);
  assert.deepEqual(await run(ARTIST, "tidal", tooClose), search);
  assert.ok(!tooClose.asked.some(toTidal));
  // The artist search with none of the name: the song search's artists of it, whose fans it doesn't tell, so one only
  // when there's no other. Two Lows there is TIDAL's search.
  const nobody = JSON.stringify({ data: [{ id: 189, name: "Lenny Kravitz", nb_fan: 1887371 }] });
  const twoLows = net(namesakeFirst, nobody);
  assert.deepEqual(await run(ARTIST, "tidal", twoLows), search);
  assert.ok(!twoLows.asked.some(toTidal));
  const oneLow = net(withoutSongsOf(413552201), nobody);
  assert.deepEqual(await run(ARTIST, "tidal", oneLow), band);
  assert.deepEqual(isrcsAsked(oneLow.asked), ["USI4R0401462"]);
});

/**
 * What Deezer, MusicBrainz and TIDAL answered on 2026-12-06 for Spotify's link to Love, Arthur Lee's band, trimmed:
 * Deezer's searches for the name list no Love; MusicBrainz links that Spotify page to the band, and has their
 * recordings with an ISRC; TIDAL credits the first to the band, 13735. [musicBrainz] stands in for its two answers.
 */
const LOVE = "https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk";
function love(musicBrainz: { url?: Answered; recordings?: Answered } = {}, first: [string, Answered][] = []): Internet {
  return internet([
    ...first,
    ["https://open.spotify.com/embed/artist/3Q6OOkfssqoMSTtl11J5Uk", fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "Love")],
    ["https://api.deezer.com/search/track?q=Love", fixture("deezer-search-track-love.json")],
    ["https://api.deezer.com/search/artist?q=Love", fixture("deezer-search-artist-love.json")],
    ["https://musicbrainz.org/ws/2/url?", musicBrainz.url ?? fixture("musicbrainz-url-spotify-love.json")],
    ["https://musicbrainz.org/ws/2/recording?", musicBrainz.recordings ?? fixture("musicbrainz-recordings-isrc-love.json")],
    ["https://api.tidal.com/v1/tracks?isrc=USEE10180966&", fixture("tidal-tracks-isrc-love-USEE10180966.json")],
    ["https://api.tidal.com/v1/tracks?isrc=", JSON.stringify({ items: [], totalNumberOfItems: 0 })],
  ]);
}

test("an artist Deezer doesn't list is found on TIDAL through MusicBrainz, by the link's own page", async () => {
  const net = love();
  musicBrainzWaits.length = 0;
  assert.deepEqual(await run(LOVE, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/13735" });
  const [lookup, search] = net.asked.filter((url) => new URL(url).host === "musicbrainz.org").map((url) => new URL(url));
  assert.deepEqual(lookup?.searchParams.getAll("resource"), ["https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"]);
  assert.equal(search?.searchParams.get("query"), "arid:34ec9a8d-c65b-48fd-bcdd-aad2f72fdb47 AND isrc:*");
  // TIDAL is asked by the first three codes MusicBrainz gives, at once, and the first with the band opens.
  assert.deepEqual(
    net.asked.filter(toTidal).map((url) => new URL(url).searchParams.get("isrc")),
    ["USEE10180966", "USEE10180954", "USEE10180962"],
  );
  // The second request to MusicBrainz waits out its one a second.
  assert.equal(musicBrainzWaits.length, 2);
  assert.ok((musicBrainzWaits[1] ?? 0) > 1_000, `waited ${musicBrainzWaits[1]} ms`);
});

test("MusicBrainz is asked as Crosstune, with where to reach whoever makes it, in the address Chrome sends as it is", async () => {
  const agents: string[] = [];
  const net = love({
    url: (_url, init) => {
      agents.push(init?.headers?.["User-Agent"] ?? "");
      return fixture("musicbrainz-url-spotify-love.json");
    },
  });
  await run(LOVE, "tidal", net);
  const version = (JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8")) as { version: string }).version;
  // Firefox sends the User-Agent asked for; Chrome sends its own instead (Chromium 158 on 2026-12-06), so each request's
  // address names the extension too, as MusicBrainz asks a client to name itself where it can't by the User-Agent.
  assert.deepEqual(agents, [`Crosstune/${version} (https://github.com/astrovm/crosstune)`]);
  const asked = net.asked.filter((url) => new URL(url).host === "musicbrainz.org");
  assert.equal(asked.length, 2);
  for (const url of asked) assert.equal(new URL(url).searchParams.get("client"), `crosstune.extension-${version}`, url);
});

test("an artist MusicBrainz can't name, or names twice, or that it can't be asked about, opens TIDAL's search", async () => {
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Love" };
  const linked = JSON.parse(fixture("musicbrainz-url-spotify-love.json")) as { relations: { artist: { id: string } }[] };
  const [relation] = linked.relations;
  assert.ok(relation !== undefined);
  const twice = JSON.stringify({ ...linked, relations: [relation, { ...relation, artist: { ...relation.artist, id: "28abfefb-cceb-4605-8330-a53b6d161403" } }] });
  const none = JSON.stringify({ ...linked, relations: [] });
  const cases: [string, { url?: Answered; recordings?: Answered }][] = [
    ["no such page", { url: { status: 404, text: fixture("musicbrainz-not-found.json") } }],
    ["no artist linked", { url: none }],
    ["two artists linked", { url: twice }],
    ["busy", { url: { status: 503, text: fixture("musicbrainz-busy.json") } }],
    ["offline", { url: "unreachable" }],
    ["busy for the recordings", { recordings: { status: 503, text: fixture("musicbrainz-busy.json") } }],
    ["no recording with a code", { recordings: JSON.stringify({ count: 0, offset: 0, recordings: [] }) }],
  ];
  for (const [what, answers] of cases) {
    const net = love(answers);
    assert.deepEqual(await run(LOVE, "tidal", net), search, what);
    assert.ok(!net.asked.some(toTidal), what);
  }
});

test("an Apple Music artist is asked of MusicBrainz under each storefront it may keep them under", async () => {
  // What iTunes, MusicBrainz and TIDAL answered for Queen on 2026-12-06, trimmed, with Deezer made to list no Queen.
  // MusicBrainz keeps Queen's Apple Music page under the UK's storefront; TIDAL has the band's recording under
  // MusicBrainz's third code only.
  const net = internet([
    ["https://itunes.apple.com/lookup?", fixture("itunes-lookup-artist-queen.json")],
    ["https://api.deezer.com/search/", JSON.stringify({ data: [], total: 0 })],
    ["https://musicbrainz.org/ws/2/url?", fixture("musicbrainz-url-apple-queen.json")],
    ["https://musicbrainz.org/ws/2/recording?", fixture("musicbrainz-recordings-isrc-queen.json")],
    ["https://api.tidal.com/v1/tracks?isrc=GBCEG0100023&", fixture("tidal-tracks-isrc-queen-GBCEG0100023.json")],
    ["https://api.tidal.com/v1/tracks?isrc=", JSON.stringify({ items: [], totalNumberOfItems: 0 })],
  ]);
  assert.deepEqual(await run("https://music.apple.com/ar/artist/queen/3296287", "tidal", net), {
    kind: "go",
    how: "exact",
    url: "https://tidal.com/browse/artist/8992",
  });
  const lookup = net.asked.map((url) => new URL(url)).find((url) => url.pathname === "/ws/2/url");
  assert.deepEqual(lookup?.searchParams.getAll("resource"), [
    "https://music.apple.com/ar/artist/3296287",
    "https://itunes.apple.com/ar/artist/id3296287",
    "https://music.apple.com/us/artist/3296287",
    "https://itunes.apple.com/us/artist/id3296287",
    "https://music.apple.com/gb/artist/3296287",
    "https://itunes.apple.com/gb/artist/id3296287",
  ]);
  // Nothing MusicBrainz has of those pages: TIDAL's search.
  const unknown = internet([
    ["https://itunes.apple.com/lookup?", fixture("itunes-lookup-artist-queen.json")],
    ["https://api.deezer.com/search/", JSON.stringify({ data: [], total: 0 })],
    ["https://musicbrainz.org/ws/2/url?", fixture("musicbrainz-url-none.json")],
  ]);
  assert.deepEqual(await run("https://music.apple.com/us/artist/queen/3296287", "tidal", unknown), {
    kind: "go",
    how: "search",
    url: "https://listen.tidal.com/search?q=Queen",
  });
  const asked = unknown.asked.map((url) => new URL(url)).find((url) => url.pathname === "/ws/2/url");
  assert.deepEqual(asked?.searchParams.getAll("resource").length, 4);
});

test("MusicBrainz is asked only by an artist's page on Spotify, Apple Music or YouTube Music", () => {
  const artist = { type: "artist", url: "" } as const;
  assert.deepEqual(musicBrainzPages({ ...artist, service: "spotify", id: "3Q6OOkfssqoMSTtl11J5Uk" }), ["https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"]);
  assert.deepEqual(musicBrainzPages({ ...artist, service: "youtubemusic", id: "UCs1lMnTZ5QWnvlSGSaeod2g" }), [
    "https://music.youtube.com/channel/UCs1lMnTZ5QWnvlSGSaeod2g",
    "https://www.youtube.com/channel/UCs1lMnTZ5QWnvlSGSaeod2g",
  ]);
  // An Apple Music link always says its storefront; without one, the US's.
  assert.deepEqual(musicBrainzPages({ ...artist, service: "applemusic", id: "4049" }), [
    "https://music.apple.com/us/artist/4049",
    "https://itunes.apple.com/us/artist/id4049",
    "https://music.apple.com/gb/artist/4049",
    "https://itunes.apple.com/gb/artist/id4049",
  ]);
  assert.deepEqual(musicBrainzPages({ ...artist, service: "soundcloud", id: "love" }), []);
  assert.deepEqual(musicBrainzPages({ service: "spotify", type: "track", id: "4cOdK2wGLETKBW3PvgPWqT", url: "" }), []);
});

test("an artist link's MusicBrainz pages go only into an artist's lookup", async () => {
  // A Spotify song's link to TIDAL is found by the song's code, with MusicBrainz never asked.
  const net = internet([
    spotifyTrackPage,
    ["https://api.deezer.com/search/track", fixture("deezer-search-track-isrc.json")],
    [TIDAL_ISRC, fixture("tidal-tracks-isrc.json")],
    ["https://api.tidal.com/v1/tracks?isrc=", JSON.stringify({ items: [], totalNumberOfItems: 0 })],
  ]);
  assert.deepEqual(await run(TRACK, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/track/491206012" });
  assert.ok(!net.asked.some((url) => new URL(url).host === "musicbrainz.org"));
});

test("the artist with the most fans is taken when Deezer's first song of the name is theirs too", async () => {
  // What Deezer and TIDAL answered for Live on 2026-12-06, trimmed: the artist search has the band with 87,740 fans,
  // Liv.E, whose name reads the same, with 1,684, and another Live with 534, so the band has 52 times the next one's
  // fans, under the fans rule's 100. The first song of the name in the song search is the band's "Lightning Crashes".
  const own = fixture("deezer-search-track-live.json");
  const net = (songs: string, artists = fixture("deezer-search-artist-live.json")) =>
    internet([
      [ARTIST_EMBED, fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "Live")],
      ["https://api.deezer.com/search/track?q=Live", songs],
      ["https://api.deezer.com/search/artist?q=Live", artists],
      ["https://api.tidal.com/v1/tracks?isrc=USRR29442180&", fixture("tidal-tracks-isrc-live.json")],
      MUSICBRAINZ_NOBODY,
    ]);
  const band = net(own);
  assert.deepEqual(await run(ARTIST, "tidal", band), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/3425" });
  assert.ok(!band.asked.some((url) => new URL(url).host === "musicbrainz.org"));
  // Another Live's song first is no sign: TIDAL's search, with TIDAL not asked.
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Live" };
  const { data } = JSON.parse(own) as { data: unknown[] };
  const night = { title: "Night", isrc: "QZ0000000001", artist: { id: 13556541, name: "Live" } };
  const other = net(JSON.stringify({ data: [night, ...data] }));
  assert.deepEqual(await run(ARTIST, "tidal", other), search);
  assert.ok(!other.asked.some(toTidal));
  // Nor is the band's song first when another of the name has as many fans.
  const tie = JSON.stringify({ data: [{ id: 168, name: "Live", nb_fan: 87740 }, { id: 12948063, name: "Liv.E", nb_fan: 87740 }] });
  const tied = net(own, tie);
  assert.deepEqual(await run(ARTIST, "tidal", tied), search);
  assert.ok(!tied.asked.some(toTidal));
});

test("the only artist of the name on Deezer is found on TIDAL", async () => {
  const all = JSON.parse(fixture("deezer-search-artist-low.json")) as { data: { id: number; name: string }[] };
  const net = low(JSON.stringify({ data: all.data.filter((artist) => artist.name !== "Low" || artist.id === 4377) }));
  assert.deepEqual(await run(ARTIST, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/19151" });
  assert.ok(net.asked.some((url) => url.startsWith("https://api.deezer.com/artist/4377/top?limit=1")));
});

/** Real rows of Deezer's song search for Low on 2026-12-06, those by the Deezer [artists], in that order. */
function lowSongs(...artists: number[]): string {
  const { data } = JSON.parse(fixture("deezer-search-track-low-namesake-first.json")) as { data: { artist: { id: number } }[] };
  return JSON.stringify({ data: artists.flatMap((id) => data.filter((song) => song.artist.id === id)) });
}

/** Spotify's link to Low, with Deezer's searches answering [songs] and [artists], and MusicBrainz answering [musicBrainz], by default knowing no one for it. */
function lowSearches(songs: string, artists: Answer, musicBrainz: [string, Answered][] = [MUSICBRAINZ_NOBODY]): Internet {
  return internet([
    ...musicBrainz,
    [ARTIST_EMBED, fixture("spotify-embed-artist.html").replaceAll("Rick Astley", "Low")],
    ["https://api.deezer.com/search/track?q=Low", songs],
    ["https://api.deezer.com/search/artist?q=Low", artists],
    ["https://api.tidal.com/v1/tracks?isrc=USI4R0401462&", fixture("tidal-tracks-isrc-low-christmas.json")],
    ["https://api.tidal.com/v1/tracks?isrc=", fixture("tidal-tracks-isrc-low-namesake-song.json")],
  ]);
}

const LOW_SEARCH = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Low" };

test("Deezer's two searches disagreeing on who the artist is leave it to the link", async () => {
  // The band's "Just Like Christmas" first in the song search and another Low's song after it, but an artist search listing
  // only that other Low, as one cut short could: neither search knows all the Lows, so neither decides.
  const { data } = JSON.parse(fixture("deezer-search-artist-low.json")) as { data: { id: number }[] };
  const net = lowSearches(lowSongs(4377, 413552201), JSON.stringify({ data: data.filter((artist) => artist.id === 413552201) }));
  assert.deepEqual(await run(ARTIST, "tidal", net), LOW_SEARCH);
  assert.ok(!net.asked.some(toTidal));
  assert.ok(net.asked.some((url) => new URL(url).host === "musicbrainz.org"));
});

test("an artist search that can't back the song search lets the link say first", async () => {
  // Made up: MusicBrainz linking the Spotify page to the band, with [isrcs] for their recordings.
  const band = { id: "f3f5b2a4-0000-4000-8000-000000000001", name: "Low" };
  const linked = (isrcs: string[]): [string, Answered][] => [
    ["https://musicbrainz.org/ws/2/url?", JSON.stringify({ relations: [{ type: "free streaming", ended: false, "target-type": "artist", artist: band }] })],
    ["https://musicbrainz.org/ws/2/recording?", JSON.stringify({ recordings: isrcs.map((isrc) => ({ "artist-credit": [{ name: "Low", artist: band }], isrcs: [isrc] })) })],
  ];
  const none: [string, [string, Answered][]][] = [
    ["naming no one", linked([])],
    ["knowing no one", [MUSICBRAINZ_NOBODY]],
    ["busy", [["https://musicbrainz.org/ws/2/url?", { status: 503, text: "" }]]],
  ];
  // Only the other Low's song in the song search, and an artist search that finds no one or fails: the song alone would
  // open that Low for a link to the band.
  for (const [what, artists] of [["finding no one", JSON.stringify({ data: [] })], ["failing", { status: 503, text: "" }]] as const) {
    const net = lowSearches(lowSongs(413552201), artists, linked(["USI4R0401462"]));
    assert.deepEqual(await run(ARTIST, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/19151" }, what);
    // MusicBrainz naming no one, or not answering: the song search says alone, as with no link.
    for (const [why, musicBrainz] of none) {
      const alone = lowSearches(lowSongs(413552201), artists, musicBrainz);
      assert.deepEqual(await run(ARTIST, "tidal", alone), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/40977172" }, `${what}, ${why}`);
      // The page is looked up once for the lookup, and a busy MusicBrainz asked three more times.
      const asks = why === "busy" ? 4 : 1;
      assert.equal(alone.asked.filter((url) => url.startsWith("https://musicbrainz.org/ws/2/url?")).length, asks, `${what}, ${why}`);
    }
  }
});

test("a Deezer artist search that fails leaves the song search to say", async () => {
  const busy = { status: 503, text: "" };
  // Only the band's song of the name: the band, as before the artist search was asked.
  assert.deepEqual(await run(ARTIST, "tidal", lowSearches(lowSongs(4377), busy)), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/19151" });
  // Two Lows' songs and no fans to tell them apart: no answer, so the link stays where it is.
  const two = lowSearches(lowSongs(4377, 413552201), busy);
  assert.deepEqual(await run(ARTIST, "tidal", two), { kind: "leave" });
  assert.ok(!two.asked.some(toTidal));
});

test("Deezer's artist of the name with nothing on TIDAL still lets the link say", async () => {
  // Love's real searches, with a made-up Love in the artist search: Deezer has no song of theirs, then one TIDAL credits to no Love.
  const { data } = JSON.parse(fixture("deezer-search-artist-love.json")) as { data: unknown[] };
  const withLove = JSON.stringify({ data: [...data, { id: 999, name: "Love", nb_fan: 3 }] });
  for (const top of [[], [{ id: 5 }]]) {
    const net = love({}, [
      ["https://api.deezer.com/search/artist?q=Love", withLove],
      ["https://api.deezer.com/artist/999/top?limit=1", JSON.stringify({ data: top })],
      ["https://api.deezer.com/artist/999/albums?limit=1", JSON.stringify({ data: [] })],
      ["https://api.deezer.com/track/5", JSON.stringify({ id: 5, isrc: "QZ0000000005" })],
    ]);
    assert.deepEqual(await run(LOVE, "tidal", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/13735" }, `${top.length} songs`);
  }
});

test("codes from the link open the artist only when TIDAL agrees on who they are", async () => {
  // TIDAL's real answer for the band's "Signed D.C.", with a made-up second Love credited first on it.
  const band = fixture("tidal-tracks-isrc-love-USEE10180966.json");
  const answer = JSON.parse(band) as { items: { artists: unknown[] }[] };
  const twoLoves = JSON.stringify({ ...answer, items: answer.items.map((item) => ({ ...item, artists: [{ id: 9999, name: "Love" }, ...item.artists] })) });
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Love" };
  assert.deepEqual(await run(LOVE, "tidal", love({}, [["https://api.tidal.com/v1/tracks?isrc=USEE10180966&", twoLoves]])), search);
  // Another of the artist's recordings credited to the band alone says which of the two it is.
  const agreed = love({}, [
    ["https://api.tidal.com/v1/tracks?isrc=USEE10180966&", twoLoves],
    ["https://api.tidal.com/v1/tracks?isrc=USEE10180954&", band],
  ]);
  assert.deepEqual(await run(LOVE, "tidal", agreed), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/13735" });
});

test("only a page MusicBrainz keeps as the artist's own, and only recordings by them alone, name the artist", async () => {
  const search = { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Love" };
  const linked = JSON.parse(fixture("musicbrainz-url-spotify-love.json")) as { relations: { type: string; artist: { name: string } }[] };
  const [relation] = linked.relations;
  assert.ok(relation !== undefined);
  const withRelation = (change: object): string => JSON.stringify({ ...linked, relations: [{ ...relation, ...change }] });
  for (const [what, url] of [
    ["a page of another kind", withRelation({ type: "fanpage" })],
    ["a page no longer theirs", withRelation({ ended: true })],
    ["an artist of another name", withRelation({ artist: { ...relation.artist, name: "Lovely" } })],
    // As Deezer's and TIDAL's names are taken: every word.
    ["an artist with a word more", withRelation({ artist: { ...relation.artist, name: "The Love" } })],
  ]) {
    const net = love({ url });
    assert.deepEqual(await run(LOVE, "tidal", net), search, what);
    assert.ok(!net.asked.some(toTidal), what);
  }
  // The kinds MusicBrainz keeps artists' own pages on Spotify, Apple Music, iTunes, YouTube and YouTube Music under, as on 2026-12-06.
  for (const type of ["free streaming", "streaming", "purchase for download", "youtube", "youtube music"]) {
    assert.deepEqual(await run(LOVE, "tidal", love({ url: withRelation({ type }) })), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/13735" }, type);
  }
  // Case and accents aside, as Deezer's and TIDAL's names are taken.
  for (const name of ["LOVE", "Lóve"]) {
    const named = withRelation({ artist: { ...relation.artist, name } });
    assert.deepEqual(await run(LOVE, "tidal", love({ url: named })), { kind: "go", how: "exact", url: "https://tidal.com/browse/artist/13735" }, name);
  }
  // The band with Arthur Lee, then Arthur Lee alone: their codes aren't asked of TIDAL.
  const { recordings } = JSON.parse(fixture("musicbrainz-recordings-isrc-love.json")) as { recordings: Record<string, unknown>[] };
  const arthur = { name: "Arthur Lee", artist: { id: "8b33b5a6-d4ab-4a5f-8c2a-e0bd5e0e2fb3", name: "Arthur Lee" } };
  const [both, alone, ...rest] = recordings;
  assert.ok(both !== undefined && alone !== undefined);
  const credited = [{ ...both, "artist-credit": [...(both["artist-credit"] as unknown[]), arthur] }, { ...alone, "artist-credit": [arthur] }, ...rest];
  const net = love({ recordings: JSON.stringify({ recordings: credited }) });
  assert.deepEqual(await run(LOVE, "tidal", net), search);
  assert.deepEqual(net.asked.filter(toTidal).map((url) => new URL(url).searchParams.get("isrc")), ["USEE10180962", "USEE10609238", "USRH10802825"]);
});

test("MusicBrainz held past its share of the lookup's time opens TIDAL's search, and a lookup given up on takes no turn", async (t) => {
  const pages = ["https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"];
  const metadata: Metadata = { title: "Love", artist: "", type: "artist", artistPages: pages };
  let held = 0;
  const slow = love({
    url: () => {
      held++;
      return new Promise<Answer>(() => {});
    },
  });
  const apis = new Apis(slow.fetch, "US", undefined, new MusicBrainzTurn());
  const { answer } = await clocked(t, async () => {
    // One lookup whose MusicBrainz answer never comes, and another given less time, waiting behind it. A TIDAL artist's
    // link has 12 fifths of a lookup's time, 1,440 ms of 600, and MusicBrainz 0.8 of that, 1,152 ms.
    const both = await Promise.all([lookFor("tidal", metadata, apis, 600), lookFor("tidal", metadata, apis, 300)]);
    const at = performance.now();
    // And the next lookup has its turn.
    const next = await lookFor("tidal", metadata, new Apis(love().fetch, "US", async () => {}));
    return { both, at, next };
  });
  assert.deepEqual(answer.both, [{ kind: "missing" }, { kind: "missing" }]);
  assert.ok(answer.at >= 1_152 && answer.at < 1_440, `${answer.at} ms`);
  // The second's turn came after it was given up on, so it never asked.
  assert.equal(held, 1);
  assert.deepEqual(answer.next, { kind: "found", url: "https://tidal.com/browse/artist/13735" });
});

/** An answer held until [give] is called, with whether it was asked and how it was given up on. */
function held(): { route: Answered; give: (answer: Answer) => void; asked: () => boolean; signal: () => AbortSignal | undefined } {
  let give: (answer: Answer) => void = () => {};
  const answer = new Promise<Answer>((resolve) => (give = resolve));
  let asked = false;
  let signal: AbortSignal | undefined;
  return {
    route: (_url, init) => {
      asked = true;
      signal = init?.signal;
      return answer;
    },
    give: (given) => give(given),
    asked: () => asked,
    signal: () => signal,
  };
}

/** Lets what's waiting on answers already given run, on a clock that goes on only as the test says. */
async function settled(): Promise<void> {
  for (let turn = 0; turn < 20; turn++) await new Promise((resolve) => setImmediate(resolve));
}

/** Low's artist link, as the extension reads it. */
const LOW: Metadata = { title: "Low", artist: "", type: "artist", artistPages: ["https://open.spotify.com/artist/0wz0jO9anccPzH04N7FLBH"] };

/** Made up: MusicBrainz linking Low's Spotify page to the band, with the band's "Just Like Christmas" among their recordings. */
const LOW_ON_MUSICBRAINZ: [string, Answered][] = (() => {
  const band = { id: "f3f5b2a4-0000-4000-8000-000000000001", name: "Low" };
  return [
    ["https://musicbrainz.org/ws/2/url?", JSON.stringify({ relations: [{ type: "free streaming", ended: false, "target-type": "artist", artist: band }] })],
    ["https://musicbrainz.org/ws/2/recording?", JSON.stringify({ recordings: [{ "artist-credit": [{ name: "Low", artist: band }], isrcs: ["USI4R0401462"] }] })],
  ];
})();

test("a slow MusicBrainz leaves the song search's artist time to open, however long Deezer took", async (t) => {
  const clocks = madeUpClocks(t);
  // A 5 s lookup: Deezer answers at 2.5 s, with only the band's song and an artist search finding no one, TIDAL 0.3 s
  // later, and MusicBrainz never.
  const songs = held();
  const artists = held();
  const tidal = held();
  const net = lowSearches(lowSongs(4377), "", [
    ["https://musicbrainz.org/ws/2/url?", () => new Promise<Answer>(() => {})],
    ["https://api.deezer.com/search/track?q=Low", songs.route],
    ["https://api.deezer.com/search/artist?q=Low", artists.route],
    ["https://api.tidal.com/v1/tracks?isrc=USI4R0401462&", tidal.route],
  ]);
  let found: unknown;
  void lookFor("tidal", LOW, new Apis(net.fetch, "US", async () => {}, new MusicBrainzTurn()), 5_000).then((match) => (found = match));
  await settled();
  clocks.tick(2_500);
  songs.give(lowSongs(4377));
  artists.give(JSON.stringify({ data: [] }));
  await settled();
  assert.ok(tidal.asked());
  clocks.tick(300);
  tidal.give(fixture("tidal-tracks-isrc-low-christmas.json"));
  // MusicBrainz's three fifths of the lookup's time count from its start, so the song's artist opens at 3 s.
  while (found === undefined && clocks.now() < 5_000) {
    await settled();
    if (found === undefined) clocks.tick(100);
  }
  assert.deepEqual(found, { kind: "found", url: "https://tidal.com/browse/artist/19151" });
  assert.equal(clocks.now(), 3_000);
});

test("the side not taken stops asking: TIDAL for the song once MusicBrainz says, and MusicBrainz or TIDAL for the link once the song says", async (t) => {
  const clocks = madeUpClocks(t);
  // The other Low's song and an artist search finding no one; MusicBrainz names the band at once, TIDAL never answers for the song.
  const theirs = held();
  const linkWins = lowSearches(lowSongs(413552201), JSON.stringify({ data: [] }), [
    ...LOW_ON_MUSICBRAINZ,
    ["https://api.tidal.com/v1/tracks?isrc=USI4R0401462&", fixture("tidal-tracks-isrc-low-christmas.json")],
    ["https://api.tidal.com/v1/tracks?isrc=", theirs.route],
  ]);
  const band = { kind: "found", url: "https://tidal.com/browse/artist/19151" };
  assert.deepEqual(await lookFor("tidal", LOW, new Apis(linkWins.fetch, "US", async () => {}, new MusicBrainzTurn()), 5_000), band);
  assert.ok(theirs.asked());
  assert.equal(theirs.signal()?.aborted, true);
  // The band's song, and MusicBrainz's recordings never coming: past MusicBrainz's three fifths the song says, and the
  // recordings aren't waited on.
  const recordings = held();
  const songWins = lowSearches(lowSongs(4377), JSON.stringify({ data: [] }), [
    ["https://musicbrainz.org/ws/2/recording?", recordings.route],
    ...LOW_ON_MUSICBRAINZ,
  ]);
  let found: unknown;
  void lookFor("tidal", LOW, new Apis(songWins.fetch, "US", async () => {}, new MusicBrainzTurn()), 5_000).then((match) => (found = match));
  while (found === undefined && clocks.now() < 5_000) {
    await settled();
    if (found === undefined) clocks.tick(100);
  }
  assert.deepEqual(found, band);
  assert.ok(recordings.asked());
  assert.equal(recordings.signal()?.aborted, true);
  // The other Low's song, and MusicBrainz naming the band but TIDAL never answering for the band's song: past
  // MusicBrainz's three fifths the song says, and the link's TIDAL request isn't waited on.
  const bands = held();
  const songWinsOverTidal = lowSearches(lowSongs(413552201), JSON.stringify({ data: [] }), [
    ...LOW_ON_MUSICBRAINZ,
    ["https://api.tidal.com/v1/tracks?isrc=USI4R0401462&", bands.route],
    ["https://api.tidal.com/v1/tracks?isrc=", fixture("tidal-tracks-isrc-low-namesake-song.json")],
  ]);
  const start = clocks.now();
  found = undefined;
  void lookFor("tidal", LOW, new Apis(songWinsOverTidal.fetch, "US", async () => {}, new MusicBrainzTurn()), 5_000).then((match) => (found = match));
  while (found === undefined && clocks.now() < start + 5_000) {
    await settled();
    if (found === undefined) clocks.tick(100);
  }
  assert.deepEqual(found, { kind: "found", url: "https://tidal.com/browse/artist/40977172" });
  assert.ok(bands.asked());
  assert.equal(bands.signal()?.aborted, true);
});

test("the link's three fifths are kept on a steady clock when the computer's clock is set back", async (t) => {
  // The computer's clock set back 10 s as the lookup starts, with the band's song, an artist search finding no one,
  // and MusicBrainz never answering: the song's artist still opens at 3 s, not a lookup failed at 5 s.
  const stalled = lowSearches(lowSongs(4377), JSON.stringify({ data: [] }), [["https://musicbrainz.org/ws/2/url?", () => new Promise<Answer>(() => {})]]);
  const back = await clocked(
    t,
    () => lookFor("tidal", LOW, new Apis(stalled.fetch, "US", async () => {}, new MusicBrainzTurn()), 5_000),
    (clocks) => clocks.moveWall(-10_000),
  );
  assert.deepEqual(back, { answer: { kind: "found", url: "https://tidal.com/browse/artist/19151" }, ms: 3_000 });
});

test("the link's three fifths are kept on a steady clock when the computer's clock is set ahead", async (t) => {
  // The computer's clock set on 10 s, with the other Low's song and MusicBrainz naming the band at 1 s: the link still says first.
  const slowLink = lowSearches(lowSongs(413552201), JSON.stringify({ data: [] }), [
    ...LOW_ON_MUSICBRAINZ.map(([url, answer]): [string, Answered] => [url, () => new Promise<Answer>((resolve) => setTimeout(() => resolve(answer as Answer), 1_000))]),
  ]);
  const ahead = await clocked(
    t,
    () => lookFor("tidal", LOW, new Apis(slowLink.fetch, "US", async () => {}, new MusicBrainzTurn()), 5_000),
    (clocks) => clocks.moveWall(10_000),
  );
  assert.deepEqual(ahead.answer, { kind: "found", url: "https://tidal.com/browse/artist/19151" });
});

/**
 * Love's codes asked of MusicBrainz on a clock that goes on only as the waits are waited out, with one turn for all its
 * asks, and when, by that clock, each request went. Each ask's page lookup is answered with each of its [urls] in turn,
 * then as on 2026-12-06, and the ask is given up on at [givenUpAt] ms.
 */
function paced(): { codes: (urls: Answer[], givenUpAt?: number) => Promise<string[]>; times: number[] } {
  let clock = 0;
  const times: number[] = [];
  const turn = new MusicBrainzTurn(() => clock);
  const codes = (urls: Answer[], givenUpAt = Infinity): Promise<string[]> => {
    const given = new AbortController();
    const timed = (answer: () => Answer): Answered => () => (times.push(clock), answer());
    const net = love({
      url: timed(() => urls.shift() ?? fixture("musicbrainz-url-spotify-love.json")),
      recordings: timed(() => fixture("musicbrainz-recordings-isrc-love.json")),
    });
    const pause = async (ms: number): Promise<void> => {
      if (clock + ms < givenUpAt) clock += ms;
      else {
        clock = givenUpAt;
        given.abort();
      }
    };
    return new Apis(net.fetch, "US", pause, turn).musicBrainzArtistIsrcs([LOVE], (name) => name === "Love", given.signal);
  };
  return { codes, times };
}

const busyFor = (retryAfter: string): Answer => ({ status: 503, text: fixture("musicbrainz-busy.json"), retryAfter });
const busyFourTimes = (last = "1"): Answer[] => [busyFor("1"), busyFor("1"), busyFor("1"), busyFor(last)];

const LOVE_LINKED: Metadata = { title: "Love", artist: "", type: "artist", artistPages: [LOVE] };

test("a MusicBrainz busy until its fourth ask still opens the TIDAL artist within the time a link has", async (t) => {
  let asks = 0;
  const net = love({ url: () => (++asks <= 3 ? busyFor("1") : fixture("musicbrainz-url-spotify-love.json")) });
  // The extension's own MusicBrainz at its own pace, on made-up clocks, as on the Samsung try, where it was busy for one link in three.
  const { answer, ms } = await clocked(t, () => lookFor("tidal", LOVE_LINKED, new Apis(net.fetch, "US", undefined, new MusicBrainzTurn())));
  assert.deepEqual(answer, { kind: "found", url: "https://tidal.com/browse/artist/13735" });
  assert.equal(asks, 4);
  // Asked at 0, 1.1, 3.3 and 7.7 s, the recordings at 8.8 s: past a plain lookup's 5 s, inside the 12 s an artist's link has.
  assert.ok(ms >= 8_800 && ms < 12_000, `${ms} ms`);
});

/**
 * The timers set from now on, by the time each was set for, until each runs or is cleared; [clearAll] clears those left,
 * so a test that finds one doesn't hold the test run up for it.
 */
function trackTimers(t: TestContext): { pending: Map<ReturnType<typeof setTimeout>, number>; clearAll: () => void } {
  const pending = new Map<ReturnType<typeof setTimeout>, number>();
  const set = globalThis.setTimeout;
  const clear = globalThis.clearTimeout;
  t.mock.method(globalThis, "setTimeout", ((run: () => void, ms?: number) => {
    const id = set(() => {
      pending.delete(id);
      run();
    }, ms);
    pending.set(id, ms ?? 0);
    return id;
  }) as typeof setTimeout);
  t.mock.method(globalThis, "clearTimeout", ((id: ReturnType<typeof setTimeout>) => {
    pending.delete(id);
    clear(id);
  }) as typeof clearTimeout);
  return {
    pending,
    clearAll: () => {
      for (const id of pending.keys()) clear(id);
      pending.clear();
    },
  };
}

test("a TIDAL artist's lookup leaves no timer behind once it's over", async (t) => {
  const { pending } = trackTimers(t);
  const found = await lookFor("tidal", LOVE_LINKED, new Apis(love().fetch, "US", async () => {}, new MusicBrainzTurn()));
  assert.deepEqual(found, { kind: "found", url: "https://tidal.com/browse/artist/13735" });
  // None left to hold the browser's worker up, as MusicBrainz's 9.6 s would.
  assert.deepEqual([...pending.values()], []);
});

test("a MusicBrainz ask given up on while it waits in line is dropped without a timer", async (t) => {
  const { pending, clearAll } = trackTimers(t);
  // MusicBrainz busy for an hour, with real timers: the first ask is told to come back then, and a second waits in line behind it.
  const apis = new Apis(love({ url: busyFor("3600") }).fetch, "US", undefined, new MusicBrainzTurn());
  const first = new AbortController();
  const second = new AbortController();
  const asking = apis.musicBrainzArtistIsrcs([LOVE], () => true, first.signal);
  const waiting = apis.musicBrainzArtistIsrcs([LOVE], () => true, second.signal);
  try {
    for (let step = 0; ![...pending.values()].some((ms) => ms > 3_000_000); step++) {
      assert.ok(step < 1_000, "the first ask waits out the hour");
      await new Promise((resolve) => setImmediate(resolve));
    }
    // The second's time runs out while it waits in line, then the first's, during its hour.
    second.abort();
    await assert.rejects(waiting);
    first.abort();
    await assert.rejects(asking);
    for (let step = 0; step < 20; step++) await new Promise((resolve) => setImmediate(resolve));
    // The second's turn has come, and it's dropped: no timer for the hour it would have waited.
    assert.deepEqual([...pending.values()], []);
  } finally {
    clearAll();
  }
});

test("only a TIDAL artist with a link has longer than the lookup's time", async (t) => {
  // Deezer never answers, so each lookup runs out of its own time. A link is kept with each, even where none goes, so only
  // what's looked for and where says how long it has.
  const net = love({}, [["https://api.deezer.com/", () => new Promise<Answer>(() => {})]]);
  const song: Metadata = { title: "Alone Again Or", artist: "Love", type: "track", artistPages: [LOVE] };
  const { answer } = await clocked(t, async () => {
    const ends: [string, number][] = [];
    for (const [what, target, metadata] of [
      ["a TIDAL artist's link", "tidal", LOVE_LINKED],
      ["a TIDAL artist's name", "tidal", { title: "Love", artist: "", type: "artist" }],
      ["a Deezer artist's link", "deezer", LOVE_LINKED],
      ["a TIDAL song", "tidal", song],
    ] as const) {
      const start = performance.now();
      assert.deepEqual(await lookFor(target, metadata, new Apis(net.fetch, "US", undefined, new MusicBrainzTurn())), { kind: "failed" }, what);
      ends.push([what, performance.now() - start]);
    }
    return ends;
  });
  assert.deepEqual(answer, [
    ["a TIDAL artist's link", 12_000],
    ["a TIDAL artist's name", 5_000],
    ["a Deezer artist's link", 5_000],
    ["a TIDAL song", 5_000],
  ]);
});

test("a busy MusicBrainz is asked again after waits that grow, as in the app", async () => {
  const { codes, times } = paced();
  // Busy twice for Love's page, asking for a second each time, as it did one lookup in three.
  assert.equal((await codes([busyFor("1"), busyFor("1")]))[0], "USEE10180966");
  // Asked again after 1.1 s, then 2.2 s, longer than the second it asks for; then the recordings, at the usual gap.
  assert.deepEqual(times, [0, 1_100, 3_300, 4_400]);
});

test("a MusicBrainz busy four times in a row is no answer, and the next ask still keeps the pace", async () => {
  const { codes, times } = paced();
  // The last time asking for 3 s.
  await assert.rejects(codes(busyFourTimes("3")), /musicbrainz\.org answered 503/);
  // Asked three more times, the last after 4.4 s, and then left alone for as long as it asks, as no wait is left to grow.
  assert.deepEqual(times, [0, 1_100, 3_300, 7_700]);
  assert.equal((await codes([]))[0], "USEE10180966");
  assert.deepEqual(times.slice(4), [10_700, 11_800]);
});

test("a busy MusicBrainz asking for longer than the growing wait is left alone that long", async () => {
  const { codes, times } = paced();
  // Three seconds the first time, longer than the 1.1 s; a second the next, shorter than the 2.2 s.
  assert.equal((await codes([busyFor("3"), busyFor("1")]))[0], "USEE10180966");
  assert.deepEqual(times, [0, 3_000, 5_200, 6_300]);
});

test("a lookup given up on while it waits to ask a busy MusicBrainz again asks no more", async () => {
  const { codes, times } = paced();
  // Given up on 2 s in, during the 2.2 s wait after the second ask.
  await assert.rejects(codes(busyFourTimes(), 2_000));
  // Nothing left waiting asks later either.
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.deepEqual(times, [0, 1_100]);
});

test("a busy MusicBrainz is left alone as long as it asks, or a while when it doesn't say", async () => {
  const pages = ["https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"];
  const metadata: Metadata = { title: "Love", artist: "", type: "artist", artistPages: pages };
  const busy = (retryAfter?: string): Answer => ({ status: 503, text: fixture("musicbrainz-busy.json"), ...(retryAfter === undefined ? {} : { retryAfter }) });
  musicBrainzWaits.length = 0;
  const pause = async (ms: number): Promise<void> => void musicBrainzWaits.push(ms);
  assert.deepEqual(await lookFor("tidal", metadata, new Apis(love({ url: busy("3") }).fetch, "US", pause)), { kind: "missing" });
  assert.deepEqual(await lookFor("tidal", metadata, new Apis(love().fetch, "US", pause)), { kind: "found", url: "https://tidal.com/browse/artist/13735" });
  assert.ok((musicBrainzWaits[1] ?? 0) > 2_900, `waited ${musicBrainzWaits.join(", ")} ms`);
  musicBrainzWaits.length = 0;
  assert.deepEqual(await lookFor("tidal", metadata, new Apis(love({ url: busy() }).fetch, "US", pause)), { kind: "missing" });
  assert.deepEqual(await lookFor("tidal", metadata, new Apis(love().fetch, "US", pause)), { kind: "found", url: "https://tidal.com/browse/artist/13735" });
  assert.ok((musicBrainzWaits[1] ?? 0) > 1_900, `waited ${musicBrainzWaits.join(", ")} ms`);
});

/**
 * How long after a busy answer saying [retryAfter] MusicBrainz is asked again, on a clock that goes on only as the waits
 * are waited out, with the time of day at Wed, 21 Oct 2030 07:28:00 GMT when it's asked first.
 */
async function askedAgainAfter(retryAfter: string): Promise<number> {
  const metadata: Metadata = { title: "Love", artist: "", type: "artist", artistPages: ["https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"] };
  const day = Date.parse("Wed, 21 Oct 2030 07:28:00 GMT");
  let clock = 0;
  const times: number[] = [];
  const turn = new MusicBrainzTurn(() => clock);
  const asked = (answer: Answer): Answered => () => (times.push(clock), answer);
  const apis = (url: Answered): Apis => new Apis(love({ url }).fetch, "US", async (ms) => void (clock += ms), turn, () => day + clock);
  const busy: Answer = { status: 503, text: fixture("musicbrainz-busy.json"), retryAfter };
  assert.deepEqual(await lookFor("tidal", metadata, apis(asked(busy))), { kind: "missing" });
  assert.deepEqual(await lookFor("tidal", metadata, apis(asked(fixture("musicbrainz-url-spotify-love.json")))), {
    kind: "found",
    url: "https://tidal.com/browse/artist/13735",
  });
  assert.equal(times[0], 0, retryAfter);
  return times[1] ?? Number.NaN;
}

test("a busy MusicBrainz that names when to come back is left alone until then, up to a minute for a date or an hour for seconds, and one gone by is no wait", async () => {
  for (const [retryAfter, wait] of [
    ["Wed, 21 Oct 2030 07:28:03 GMT", 3_000],
    ["Wed, 21 Oct 2030 07:27:00 GMT", 1_100],
    // Half a minute after a computer clock two hours behind: a minute at most, as the date hangs on that clock.
    ["Wed, 21 Oct 2030 09:28:30 GMT", 60_000],
    // Seconds hang on no clock: an hour is waited out, and more is held to an hour, however many digits it takes.
    ["3600", 3_600_000],
    ["7200", 3_600_000],
    ["9223372036854775807", 3_600_000],
    ["9223372036854775808", 3_600_000],
    ["999999999999999999999999", 3_600_000],
  ] as const) {
    assert.equal(await askedAgainAfter(retryAfter), wait, retryAfter);
  }
});

test("a Retry-After that's neither seconds nor a date is read as not said", async () => {
  // Only digits are seconds, and only an HTTP date, with its names of day and month, is a date: anything else gets the
  // 2 s for none named, as in the app, not a date Date.parse makes of it, long gone by.
  // "1/2" and "1:00" hold the characters just before "0" and just after "9".
  for (const retryAfter of ["-1", "1.5", "", "+5", "2030-10-21", "1/2", "1:00"]) {
    assert.equal(await askedAgainAfter(retryAfter), 2_000, retryAfter);
  }
  assert.equal(await askedAgainAfter("Wed, 21 Oct 2030 07:28:03 GMT"), 3_000);
});

test("a date to come back at is read only in HTTP's three forms, strictly, as in the app", async () => {
  // At Wed, 21 Oct 2030 07:28:00 GMT: 3 s ahead is waited out, one gone by is only the usual gap, and anything that isn't
  // one of HTTP's dates gets the 2 s for none named.
  const waits = [
    // HTTP's three forms: IMF-fixdate, RFC 850 and asctime, whose day of the month can be one digit after a space.
    ["Mon, 21 Oct 2030 07:28:03 GMT", 3_000],
    ["Monday, 21-Oct-30 07:28:03 GMT", 3_000],
    ["Mon Oct 21 07:28:03 2030", 3_000],
    ["Mon Oct  1 07:28:03 2030", 1_100],
    // RFC 850's two-digit year more than 50 years ahead is the century before: 2080 is ahead, 2081 is 1981.
    ["Monday, 21-Oct-80 07:28:03 GMT", 60_000],
    ["Monday, 21-Oct-81 07:28:03 GMT", 1_100],
    // No weekday, no time, another time zone, lowercase, more after it, a two-digit year where four go, or a day,
    // hour or second that isn't one.
    ["21 Oct 2030 07:28:03 GMT", 2_000],
    ["Jan 1 2030", 2_000],
    ["Mon, 21 Oct 2030 07:28:03 PST", 2_000],
    ["Mon, 21 Oct 2030 07:28:03 +0100", 2_000],
    ["mon, 21 oct 2030 07:28:03 gmt", 2_000],
    ["Mon, 21 Oct 2030 07:28:03 GMT and on", 2_000],
    ["Mon, 21 Oct 30 07:28:03 GMT", 2_000],
    ["Mon, 32 Oct 2030 07:28:03 GMT", 2_000],
    ["Fri, 29 Feb 2030 07:28:03 GMT", 2_000],
    ["Mon, 21 Oct 2030 24:00:00 GMT", 2_000],
    ["Mon, 21 Oct 2030 07:60:00 GMT", 2_000],
    ["Mon, 21 Oct 2030 07:28:60 GMT", 2_000],
  ] as const;
  const got: [string, number][] = [];
  for (const [retryAfter] of waits) got.push([retryAfter, await askedAgainAfter(retryAfter)]);
  assert.deepEqual(got, waits);
});

test("two lookups at once keep to MusicBrainz's one request a second, by a clock that only goes on", async () => {
  const pages = ["https://open.spotify.com/artist/3Q6OOkfssqoMSTtl11J5Uk"];
  const metadata: Metadata = { title: "Love", artist: "", type: "artist", artistPages: pages };
  // A clock that goes on only as the waits are waited out, as a monotonic one goes on whatever the computer's clock says.
  let clock = 0;
  const times: number[] = [];
  const net = love({
    url: () => {
      times.push(clock);
      return fixture("musicbrainz-url-spotify-love.json");
    },
    recordings: () => {
      times.push(clock);
      return fixture("musicbrainz-recordings-isrc-love.json");
    },
  });
  const apis = new Apis(net.fetch, "US", async (ms) => void (clock += ms), new MusicBrainzTurn(() => clock));
  const band = { kind: "found", url: "https://tidal.com/browse/artist/13735" };
  assert.deepEqual(await Promise.all([lookFor("tidal", metadata, apis), lookFor("tidal", metadata, apis)]), [band, band]);
  assert.deepEqual(times, [0, 1_100, 2_200, 3_300]);
});

test("an artist link to a service other than TIDAL asks MusicBrainz nothing", async () => {
  const net = internet([
    [ARTIST_EMBED, fixture("spotify-embed-artist.html")],
    ["https://api.deezer.com/search/artist", fixture("deezer-search-artist-rick-astley.json")],
  ]);
  const decision = await run(ARTIST, "deezer", net);
  assert.equal(decision.kind, "go");
  assert.ok(!net.asked.some((url) => new URL(url).host === "musicbrainz.org"));
});

test("Spotify is found through ListenBrainz and the song's own page", async () => {
  const id = "4PTG3Z6ehGkBFwjybzWkR8";
  const net = internet([
    ["https://api.deezer.com/track/3135556", fixture("deezer-track.json")],
    ["https://labs.api.listenbrainz.org/", JSON.stringify([{ spotify_track_ids: [id] }])],
    [`https://open.spotify.com/embed/track/${id}`, spotifyEmbed("Harder, Better, Faster, Stronger", "Daft Punk", 224_000)],
  ]);
  assert.deepEqual(await run("https://www.deezer.com/en/track/3135556", "spotify", net), {
    kind: "go",
    how: "exact",
    url: `https://open.spotify.com/track/${id}`,
  });
});

// Deezer, ListenBrainz and Spotify's embed pages for Be Her on 2026-12-12, trimmed. The video came first.
const BE_HER = "https://www.deezer.com/track/3834003271";
const videoId = "1kltf0u3dVgbFzxYtBE0cp";
const audioId = "05CjWFAcAlY6O9po6Qwakk";
const beHer = { name: "Be Her", artists: [{ name: "Ella Langley" }], type: "track" };
const video = embedOf({ ...beHer, duration: 217_749, isMusicVideo: true, hasVideo: true });
const audio = embedOf({ ...beHer, duration: 217_240, isMusicVideo: false, hasVideo: false });
const onSpotify = (id: string): Decision => ({ kind: "go", how: "exact", url: `https://open.spotify.com/track/${id}` });

function spotifyPages(pages: [string, Answered][], duration = 217): Internet {
  return internet([
    ["https://api.deezer.com/track/3834003271", JSON.stringify({ title: "Be Her", artist: { name: "Ella Langley" }, duration })],
    ["https://labs.api.listenbrainz.org/", JSON.stringify([{ spotify_track_ids: pages.map(([id]) => id) }])],
    ...pages.map(([id, page]): [string, Answered] => [`https://open.spotify.com/embed/track/${id}`, page]),
  ]);
}

test("Spotify opens Be Her on audio even though ListenBrainz lists the music video first", async () => {
  const net = spotifyPages([[videoId, video], [audioId, audio]]);
  assert.deepEqual(await run(BE_HER, "spotify", net), onSpotify(audioId));
  assert.equal(net.asked.length, 4);
});

test("Spotify prefers the first matching audio only among songs of the same length rank", async () => {
  const other = embedOf({ ...beHer, duration: 217_000, isMusicVideo: false, hasVideo: true });
  const pages: [string, Answered][] = [
    [videoId, video],
    ["cover", embedOf({ ...beHer, artists: [{ name: "Someone Else" }], duration: 217_000, isMusicVideo: false })],
    ["mix", embedOf({ ...beHer, name: "Be Her (Remix)", duration: 217_000, isMusicVideo: false })],
    ["other", other],
    [audioId, audio],
  ];
  for (const seconds of [217, 0, 300]) {
    assert.deepEqual(await run(BE_HER, "spotify", spotifyPages(pages, seconds)), onSpotify("other"));
  }
  for (const duration of [208_999, 209_000, 225_000, 225_001, undefined]) {
    const copy = embedOf({ ...beHer, duration, isMusicVideo: false });
    const close = duration === 209_000 || duration === 225_000;
    const pairOfSongs: [string, Answered][] = [[videoId, video], ["copy", copy]];
    for (const pair of [pairOfSongs, [...pairOfSongs].reverse()]) {
      assert.deepEqual(await run(BE_HER, "spotify", spotifyPages(pair)), onSpotify(close ? "copy" : videoId));
    }
  }
});

test("Spotify keeps ListenBrainz order when the first song or its alternative has no reliable video flag", async () => {
  for (const isMusicVideo of [undefined, null, "true", "false", 0, 1, {}, []]) {
    const unknown = embedOf({ ...beHer, duration: 217_000, isMusicVideo, hasVideo: true });
    const first = spotifyPages([["first", unknown], [audioId, audio]]);
    assert.equal((await new Apis(first.fetch, "US").spotifySong("first"))?.isMusicVideo, undefined);
    assert.deepEqual(await run(BE_HER, "spotify", first), onSpotify("first"));
    assert.deepEqual(await run(BE_HER, "spotify", spotifyPages([[videoId, video], ["second", unknown]])), onSpotify(videoId));
  }
  assert.deepEqual(await run(BE_HER, "spotify", spotifyPages([[videoId, video]])), onSpotify(videoId));
});

test("Spotify uses a matching song even when another page fails", async () => {
  for (const page of ["unreachable", { status: 503 }, { status: 404 }, "<html></html>"]) {
    assert.deepEqual(await run(BE_HER, "spotify", spotifyPages([["bad", page], [audioId, audio]])), onSpotify(audioId));
    assert.deepEqual(await run(BE_HER, "spotify", spotifyPages([[videoId, video], ["bad", page]])), onSpotify(videoId));
  }
});

test("Spotify waits for the first audio in ListenBrainz order even when the video answers at once", async (t) => {
  const slow = held();
  const net = spotifyPages([[videoId, video], [audioId, slow.route], ["another", audio]]);
  const { answer } = await clocked(t, () => run(BE_HER, "spotify", net), () => setTimeout(() => slow.give(audio), 4_000));
  assert.deepEqual(answer, onSpotify(audioId));
});

test("Spotify gives the first match the full lookup time when another page is gone", async (t) => {
  const slow = held();
  const net = spotifyPages([["gone", { status: 404 }], [audioId, slow.route]]);
  const { answer } = await clocked(t, () => run(BE_HER, "spotify", net), () => setTimeout(() => slow.give(audio), 4_800));
  assert.deepEqual(answer, onSpotify(audioId));
});

test("Spotify uses a matching song before a stalled page exhausts the lookup", async (t) => {
  const slow = held();
  const net = spotifyPages([["slow", slow.route], [audioId, audio]]);
  const track: Metadata = { title: "Be Her", artist: "Ella Langley", type: "track", lengthMs: 217_000 };
  const { answer, ms } = await clocked(t, () => lookFor("spotify", track, new Apis(net.fetch, "US"), 1_000));
  assert.deepEqual(answer, { kind: "found", url: `https://open.spotify.com/track/${audioId}` });
  assert.equal(ms, 900);
  assert.equal(slow.signal()?.aborted, true);
});

test("Spotify leaves the original link alone if ListenBrainz omits the list of tracks", async () => {
  for (const reply of [[], [{}], [{ spotify_track_ids: null }], [{ spotify_track_ids: {} }]]) {
    const net = internet([
      ["https://api.deezer.com/track/3834003271", JSON.stringify({ title: "Be Her", artist: { name: "Ella Langley" }, duration: 217 })],
      ["https://labs.api.listenbrainz.org/", JSON.stringify(reply)],
    ]);
    assert.deepEqual(await run(BE_HER, "spotify", net), { kind: "leave" });
  }
});

test("Spotify searches when the only page is permanently gone", async () => {
  const gone = spotifyPages([["gone", { status: 410 }]]);
  assert.deepEqual(await run(BE_HER, "spotify", gone), { kind: "go", how: "search", url: "https://open.spotify.com/search/Be%20Her%20Ella%20Langley" });
});

test("Spotify treats a missing page as gone and a busy one as a failed lookup until the next try", async () => {
  const gone = spotifyPages([["gone", { status: 404 }]]);
  assert.deepEqual(await run(BE_HER, "spotify", gone), { kind: "go", how: "search", url: "https://open.spotify.com/search/Be%20Her%20Ella%20Langley" });
  let tries = 0;
  const retry = spotifyPages([
    ["other", spotifyEmbed("Other", "Ella Langley")],
    [audioId, () => ++tries === 1 ? { status: 503, text: audio } : audio],
  ]);
  assert.deepEqual(await run(BE_HER, "spotify", retry), { kind: "leave" });
  assert.deepEqual(await run(BE_HER, "spotify", retry), onSpotify(audioId));
  assert.deepEqual(await run(BE_HER, "spotify", spotifyPages([["offline", "unreachable"]])), { kind: "leave" });
});

test("Spotify cannot say a song is missing when the embed page is unreadable", async () => {
  const net = spotifyPages([["bad", "<html></html>"]]);
  await assert.rejects(new Apis(net.fetch, "US").spotifySong("bad"), /Unreadable Spotify embed page/);
  assert.deepEqual(await run(BE_HER, "spotify", net), { kind: "leave" });
});

test("Spotify does not hide a programming error behind a matching page", async () => {
  const net = spotifyPages([["bug", () => { throw new Error("bug"); }], [audioId, audio]]);
  await assert.rejects(run(BE_HER, "spotify", net), /bug/);
});

test("Spotify without a known match opens its search", async () => {
  const net = internet([
    ["https://api.deezer.com/track/3135556", fixture("deezer-track.json")],
    ["https://labs.api.listenbrainz.org/", JSON.stringify([{ spotify_track_ids: [] }])],
  ]);
  assert.deepEqual(await run("https://www.deezer.com/en/track/3135556", "spotify", net), {
    kind: "go",
    how: "search",
    url: "https://open.spotify.com/search/Harder%2C%20Better%2C%20Faster%2C%20Stronger%20Daft%20Punk",
  });
});

test("YouTube Music and YouTube open each other's videos and playlists as themselves", async () => {
  const music = internet([]);
  assert.deepEqual(await run("https://music.youtube.com/watch?v=dQw4w9WgXcQ", "youtube", music), {
    kind: "go",
    how: "direct",
    url: "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
  });
  assert.deepEqual(await run("https://music.youtube.com/playlist?list=OLAK5uy_abcdefghijkl", "youtube", music), {
    kind: "go",
    how: "direct",
    url: "https://www.youtube.com/playlist?list=OLAK5uy_abcdefghijkl",
  });
  assert.deepEqual(music.asked, []);
  const video = internet([["https://music.youtube.com/youtubei/v1/next", fixture("ytm-next-video.json")]]);
  assert.deepEqual(await run("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "youtubemusic", video), {
    kind: "go",
    how: "direct",
    url: "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
  });
});

test("a YouTube video that isn't music is left on YouTube", async () => {
  const tutorial = internet([
    ["https://music.youtube.com/youtubei/v1/next", ugcVideo],
    ["https://www.youtube.com/youtubei/v1/player", JSON.stringify({ microformat: { playerMicroformatRenderer: { category: "Education" } } })],
  ]);
  assert.deepEqual(await run("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "spotify", tutorial), { kind: "leave" });
  const unknown = internet([["https://music.youtube.com/youtubei/v1/next", "unreachable"]]);
  assert.deepEqual(await run("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "spotify", unknown), { kind: "leave" });
});

test("a YouTube video that a creator filed under Music counts as music", async () => {
  const net = internet([
    ["https://music.youtube.com/youtubei/v1/next", ugcVideo],
    ["https://www.youtube.com/youtubei/v1/player", JSON.stringify({ microformat: { playerMicroformatRenderer: { category: "Music" } } })],
    ["https://www.youtube.com/oembed", fixture("youtube-oembed.json")],
    ["https://itunes.apple.com/search", fixture("itunes-search-song.json")],
  ]);
  const decision = await run("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "applemusic", net);
  assert.ok(decision.kind === "go" && decision.how === "exact");
});

test("YouTube's embed refusal falls back to what YouTube Music says the video is", async () => {
  const net = internet([
    ["https://music.youtube.com/youtubei/v1/next", fixture("ytm-next-video.json")],
    ["https://www.youtube.com/oembed", { status: 401 }],
    ["https://itunes.apple.com/search", fixture("itunes-search-song.json")],
  ]);
  const decision = await run("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "applemusic", net);
  assert.ok(decision.kind === "go" && decision.how === "exact");
});

test("YouTube Music albums are named from its browse page", async () => {
  const net = internet([
    ["https://music.youtube.com/youtubei/v1/browse", fixture("ytm-browse-album.json")],
    ["https://api.deezer.com/search/album", JSON.stringify({ data: [{ title: "Discovery", link: "https://www.deezer.com/album/302127", artist: { name: "Daft Punk" } }] })],
  ]);
  assert.deepEqual(await run("https://music.youtube.com/browse/MPREb_7ltM34kr0mH", "deezer", net), {
    kind: "go",
    how: "exact",
    url: "https://www.deezer.com/album/302127",
  });
});

test("playlists of other services are left alone", async () => {
  const net = internet([]);
  assert.deepEqual(await run("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M", "deezer", net), { kind: "leave" });
  assert.deepEqual(await run("https://soundcloud.com/flume/sets/some-set", "deezer", net), { kind: "leave" });
  assert.deepEqual(net.asked, []);
});

test("a SoundCloud song that isn't found elsewhere stays on SoundCloud", async () => {
  const net = internet([
    ["https://soundcloud.com/oembed", fixture("soundcloud-oembed.json")],
    ["https://itunes.apple.com/search", JSON.stringify({ results: [] })],
  ]);
  assert.deepEqual(await run("https://soundcloud.com/flume/never-be-like-you", "applemusic", net), { kind: "leave" });
});

test("SoundCloud as the destination reads the key from its site and picks the artist's own upload", async () => {
  const key = "a".repeat(32);
  const net = internet([
    [TRACK_EMBED, spotifyEmbed("Never Be Like You feat. Kai", "Flume", 233_000)],
    ["https://soundcloud.com/", '<html><script crossorigin src="https://a-v2.sndcdn.com/assets/app.js"></script></html>'],
    ["https://a-v2.sndcdn.com/assets/app.js", `x={client_id:"${key}"}`],
    [/^https:\/\/api-v2\.soundcloud\.com\/search\/tracks.*client_id=a{32}/, fixture("soundcloud-search-tracks.json")],
  ]);
  assert.deepEqual(await run(TRACK, "soundcloud", net), { kind: "go", how: "exact", url: "https://soundcloud.com/flume/never-be-like-you-feat-kai" });
});

test("SoundCloud's key is read again when SoundCloud turns the old one away", async () => {
  const first = "a".repeat(32);
  const second = "b".repeat(32);
  let page = 0;
  const net = internet([
    [TRACK_EMBED, spotifyEmbed("Never Be Like You feat. Kai", "Flume", 233_000)],
    ["https://soundcloud.com/", () => `<script crossorigin src="https://a-v2.sndcdn.com/assets/app${page++}.js"></script>`],
    ["https://a-v2.sndcdn.com/assets/app0.js", `client_id:"${first}"`],
    ["https://a-v2.sndcdn.com/assets/app1.js", `client_id:"${second}"`],
    [new RegExp(`client_id=${first}`), { status: 401 }],
    [new RegExp(`client_id=${second}`), fixture("soundcloud-search-tracks.json")],
  ]);
  const decision = await run(TRACK, "soundcloud", net);
  assert.equal(decision.kind, "go");
});

test("a short link is followed to the item it leads to", async () => {
  const net = internet([
    ["https://spotify.link/abc", { url: `${TRACK}?si=x` }],
    [TRACK_EMBED, fixture("spotify-embed-track.html")],
    ["https://itunes.apple.com/search", fixture("itunes-search-song.json")],
  ]);
  const decision = await run("https://spotify.link/abc", "applemusic", net);
  assert.ok(decision.kind === "go" && decision.how === "exact");
});

test("a short link whose page redirects with script is read from the page", async () => {
  const net = internet([
    ["https://spotify.link/abc", { url: "https://spotify.link/abc", text: `<script>location="${TRACK}"</script>` }],
    [TRACK_EMBED, fixture("spotify-embed-track.html")],
    ["https://itunes.apple.com/search", fixture("itunes-search-song.json")],
  ]);
  assert.equal((await run("https://spotify.link/abc", "applemusic", net)).kind, "go");
});

test("a short link that leads nowhere known is left alone", async () => {
  const net = internet([["https://spotify.link/abc", { url: "https://example.com/", text: "" }]]);
  assert.deepEqual(await run("https://spotify.link/abc", "applemusic", net), { kind: "leave" });
  assert.deepEqual(await run("https://spotify.link/abc", "applemusic", internet([["https://spotify.link/abc", "unreachable"]])), { kind: "leave" });
});

test("an album opens on the search of a service that can't look albums up", async () => {
  const lookup = JSON.stringify({ results: [{ wrapperType: "collection", collectionName: "Discovery", artistName: "Daft Punk" }] });
  const net = internet([["https://itunes.apple.com/lookup", lookup]]);
  assert.deepEqual(await run("https://music.apple.com/us/album/discovery/697194953", "spotify", net), {
    kind: "go",
    how: "search",
    url: "https://open.spotify.com/search/Discovery%20Daft%20Punk",
  });
});

test("a TIDAL link is named from TIDAL's own page", async () => {
  const net = internet([
    ["https://tidal.com/track/77646164", fixture("tidal-track.html")],
    ["https://itunes.apple.com/search", JSON.stringify({ results: [] })],
  ]);
  assert.deepEqual(await run("https://tidal.com/browse/track/77646164", "applemusic", net), {
    kind: "go",
    how: "search",
    url: "https://music.apple.com/search?term=Pleasant%20Relief%20Afterhour%20Chillout",
  });
});

test("an Apple Music link is looked up in the storefront it came from", async () => {
  const net = internet([["https://itunes.apple.com/lookup", fixture("itunes-lookup-song.json")], ["https://api.deezer.com/search/track", JSON.stringify({ data: [] })]]);
  await run("https://music.apple.com/ar/album/never-gonna-give-you-up/1?i=1773293184", "deezer", net);
  assert.match(net.asked[0] ?? "", /lookup\?id=1773293184&country=ar$/);
});

test("a shared guest cannot stand in for two different lead artists", async () => {
  const source = "Alpha featuring Bea";
  const pick = (artist: string, ...names: string[]) => {
    const results = names.map((artistName, index) => ({
      trackName: "Song", artistName, trackViewUrl: `https://music.apple.com/album/song/${index + 1}`,
    }));
    return run(TRACK, "applemusic", internet([
      [TRACK_EMBED, spotifyEmbed("Song", artist)],
      ["https://itunes.apple.com/search", JSON.stringify({ results })],
    ]));
  };
  const exact = (id: number) => ({ kind: "go", how: "exact", url: `https://music.apple.com/album/song/${id}` });
  for (const other of ["Beta feat. Bea", "Beta (ft. Bea)", "Beta ［ｆｅａｔ． Bea］", "Beta, Bea"]) {
    for (const right of ["Alpha, Bea", source, "Alpha", "Alpha & Bea"]) {
      assert.deepEqual(await pick(source, other, right), exact(2));
    }
    assert.deepEqual(await pick(source, other), {
      kind: "go", how: "search", url: "https://music.apple.com/search?term=Song%20Alpha%20featuring%20Bea",
    });
  }
  // Some services list the song under the guest's name alone.
  assert.deepEqual(await pick("Bea", source), exact(1));
  assert.deepEqual(await pick(source, "Bea"), exact(1));
  assert.deepEqual(await pick("Alpha, Bea", "Beta feat. Bea", source), exact(2));
  assert.deepEqual(await pick("Alpha （ＦＴ． Bea）", "Beta featuring Bea", "Alpha, Bea"), exact(2));
  assert.deepEqual(await pick("Alpha & Charlie feat. Bea", "Charlie feat. Dawn"), exact(1));
});

test("a band credit cannot open a song by half the band", async () => {
  const pick = async (artist: string, names: string[]) => {
    const results = names.map((artistName, index) => ({ trackName: "Song", artistName, trackViewUrl: `https://music.apple.com/album/song/${index + 1}` }));
    const net = internet([["https://itunes.apple.com/search", JSON.stringify({ results })]]);
    return lookFor("applemusic", { title: "Song", artist, type: "track" }, new Apis(net.fetch, "US"));
  };
  assert.deepEqual(await pick("ＡＣ／ＤＣ", ["DC", "AC/DC"]), { kind: "found", url: "https://music.apple.com/album/song/2" });
  assert.deepEqual(await pick("AC/DC", ["DC"]), { kind: "missing" });
  for (const credit of ["AC/DC [with Guest]", "AC/DC×Guest", "Guest feat. AC/DC"]) {
    assert.deepEqual(await pick("AC/DC", ["DC", credit]), { kind: "found", url: "https://music.apple.com/album/song/2" }, credit);
  }
  for (const artist of ["AC/DC [with Guest]", "Fake Duo feat. AC/DC", "ＡＣ／ＤＣ ｆｅａｔ． Guest", "ＡＣ／ＤＣ（feat. Guest）"]) {
    assert.deepEqual(await pick(artist, ["DC", "AC/DC"]), { kind: "found", url: "https://music.apple.com/album/song/2" });
  }
  assert.deepEqual(await pick("Simon & Garfunkel", ["Simon"]), { kind: "missing" });
  assert.deepEqual(await pick("Ann/Bea", ["Ann", "Ann/Bea"]), { kind: "found", url: "https://music.apple.com/album/song/2" });
  assert.deepEqual(await pick("Ann/Bea", ["Bea"]), { kind: "found", url: "https://music.apple.com/album/song/1" });
});

test("SoundCloud checks both the credited artist and the uploader before using a band's song", async () => {
  const pick = (type: "album" | "track" | "artist", collection: object[], artist = "AC/DC") => {
    const net = internet([
      ["https://soundcloud.com/", '<script crossorigin src="https://a-v2.sndcdn.com/assets/app.js"></script>'],
      ["https://a-v2.sndcdn.com/assets/app.js", `x={client_id:"${"a".repeat(32)}"}`],
      [`https://api-v2.soundcloud.com/search/${type === "artist" ? "users" : type + "s"}`, JSON.stringify({ collection })],
    ]);
    return lookFor("soundcloud", { title: "Song", artist, type }, new Apis(net.fetch, "US"));
  };
  const row = (username: string, slug: string) => ({ title: "Song", user: { username }, permalink_url: `https://soundcloud.com/${slug}/song` });
  const band = row("AC/DC", "acdc");
  const part = row("DC", "dc");
  assert.deepEqual(await pick("track", [part], "DC"), { kind: "found", url: part.permalink_url });
  assert.deepEqual(await pick("track", [{ ...part, publisher_metadata: { artist: "Band" } }], "Band"), { kind: "missing" });
  assert.deepEqual(await pick("artist", []), { kind: "missing" });
  const artist = { username: "Song", verified: true, permalink_url: "https://soundcloud.com/song" };
  assert.deepEqual(await pick("artist", [{ ...artist, verified: false, permalink_url: part.permalink_url }, artist]), { kind: "found", url: artist.permalink_url });
  assert.deepEqual(await pick("artist", [{ ...artist, permalink_url: "" }]), { kind: "missing" });
  assert.deepEqual(await pick("album", [{ title: "Song", permalink_url: band.permalink_url }]), { kind: "missing" });
  const signed = { ...part, publisher_metadata: { artist: "AC/DC" } };
  assert.deepEqual(await pick("track", [{ ...signed, user: undefined }]), { kind: "missing" });
  assert.deepEqual(await pick("track", [{ ...signed, user: { username: "Label", verified: true } }]),
    { kind: "found", url: part.permalink_url });
  assert.deepEqual(await pick("track", [{ ...band, title: "" }]), { kind: "missing" });
  assert.deepEqual(await pick("album", [part, band]), { kind: "found", url: band.permalink_url });
  assert.deepEqual(await pick("track", [{ ...part, publisher_metadata: { artist: "AC/DC" } }]), { kind: "missing" });
  assert.deepEqual(await pick("track", [{ ...band, permalink_url: "" }, band]), { kind: "found", url: band.permalink_url });
});

test("YouTube Music needs a playable row naming the band", async () => {
  const column = (text: string) => ({ musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text }] } } });
  const row = (credit: string, videoId: string) => ({
    musicResponsiveListItemRenderer: { flexColumns: [column("Song"), column(credit + " • Studio • 3:00")], playlistItemData: { videoId } },
  });
  const net = internet([["https://music.youtube.com/youtubei/v1/search", JSON.stringify({
    contents: [row("AC/DC", ""), row("DC", "wrong000000"), row("AC/DC", "right000000")],
  })]]);
  assert.deepEqual(await lookFor("youtubemusic", { title: "Song", artist: "AC/DC", type: "track" }, new Apis(net.fetch, "US")),
    { kind: "found", url: "https://music.youtube.com/watch?v=right000000" });
});

test("only a playable copy within the recording length can establish a whole credit", async () => {
  const solo = "https://music.apple.com/album/song/1";
  const duo = "https://music.apple.com/album/song/2";
  const pick = (trackTimeMillis: number, trackViewUrl = duo) => {
    const results = [
      { trackName: "Song", artistName: "Ann", trackViewUrl: solo, trackTimeMillis: 180_000 },
      { trackName: "Song", artistName: "Ann/Bea", trackViewUrl, trackTimeMillis },
    ];
    const net = internet([["https://itunes.apple.com/search", JSON.stringify({ results })]]);
    return lookFor("applemusic", { title: "Song", artist: "Ann/Bea", type: "track", lengthMs: 180_000 }, new Apis(net.fetch, "US"));
  };
  for (const duration of [172_000, 180_000, 188_000]) assert.deepEqual(await pick(duration), { kind: "found", url: duo });
  for (const duration of [171_999, 188_001]) assert.deepEqual(await pick(duration), { kind: "found", url: solo });
  assert.deepEqual(await pick(180_000, ""), { kind: "found", url: solo });
});

/** Keep the fixture methods when the matcher starts its own lookup. */
function fixtureApis(): Apis {
  const apis = new Apis(internet([]).fetch, "US");
  apis.forLookup = () => apis;
  return apis;
}

test("Deezer credits a playable group recording of the right length", async () => {
  const apis = fixtureApis();
  const solo = "https://www.deezer.com/track/1";
  const duo = "https://www.deezer.com/track/2";
  const pick = (duration: number, link = duo) => {
    apis.deezerSearch = async () => [
      { title: "Ann", duration: 180, link: solo },
      { title: "Ann", artist: { name: "Ann/Bea" }, duration, link },
    ];
    return lookFor("deezer", { type: "track", title: "Ann", artist: "Ann/Bea", lengthMs: 180_000 }, apis);
  };
  assert.deepEqual(await pick(180), { kind: "found", url: duo });
  assert.deepEqual(await pick(240), { kind: "found", url: solo });
  assert.deepEqual(await pick(180, ""), { kind: "found", url: solo });
  apis.deezerSearch = async () => [{ name: "Ann", link: "https://www.deezer.com/artist/1" }];
  assert.deepEqual(await lookFor("deezer", { type: "artist", title: "Ann", artist: "AC/DC" }, apis),
    { kind: "found", url: "https://www.deezer.com/artist/1" });
});

test("Spotify and YouTube Music use recording length before treating a slash as part of the name", async () => {
  const apis = fixtureApis();
  const metadata: Metadata = { type: "track", artist: "Ann/Bea", title: "Song", lengthMs: 180_000 };
  const column = (text: string) => ({ musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text }] } } });
  apis.spotifyIds = async () => ["solo", "duo"];
  for (const mins of [3, 4]) {
    const id = mins === 3 ? "duo" : "solo";
    apis.spotifySong = async (key) => ({
      isMusicVideo: undefined,
      url: "https://open.spotify.com/track/" + key,
      metadata: key === "solo" ? { ...metadata, artist: "Ann" } : { ...metadata, lengthMs: mins * 60_000 },
    });
    apis.youtubeMusicSearch = async () => ["solo", "duo"].map((videoId) => ({
      flexColumns: [column("Song"), column(videoId === "solo" ? "Ann • Album • 3:00" : "Ann/Bea • Album • " + mins + ":00")],
      playlistItemData: { videoId },
    }));
    assert.deepEqual(await lookFor("spotify", metadata, apis), { kind: "found", url: "https://open.spotify.com/track/" + id });
    assert.deepEqual(await lookFor("youtubemusic", metadata, apis), { kind: "found", url: "https://music.youtube.com/watch?v=" + id });
  }
});

test("TIDAL checks group credits before requesting barcodes and again among albums under each barcode", async () => {
  const apis = fixtureApis();
  const metadata: Metadata = { type: "album", title: "Album", artist: "Ann/Bea" };
  const album = (id: number, ...names: string[]) => ({ id, title: "Album", artists: names.map((name) => ({ name })) });
  apis.deezerSearch = async () => [
    { id: 9, title: "Album" },
    ...["Ann", "Ann/Bea"].map((name, id) => ({ id, title: "Album", artist: { name } })),
  ];
  apis.deezer = async (path) => ({ upc: path });
  apis.tidalAlbumsByUpc = async (upc) => upc === "album/0" ? [album(1, "Ann")] : [album(2, "Bea"), album(3, "Ann/Bea")];
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "found", url: "https://tidal.com/browse/album/3" });
  apis.tidalAlbumsByUpc = async () => [album(4, "Ann", "Bea")];
  assert.deepEqual(await lookFor("tidal", { ...metadata, artist: "Ann", upc: "123" }, apis),
    { kind: "found", url: "https://tidal.com/browse/album/4" });
  const requests: string[] = [];
  apis.deezerSearch = async () => [0, 1, 2, 3].map((id) => ({ id, title: "Album", artist: { name: "Ann" } }));
  apis.deezer = async (path) => { requests.push(path); return undefined; };
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "missing" });
  assert.equal(requests.length, 3);
});

test("a recording code or a matching group credit on Deezer rules out a solo TIDAL copy", async () => {
  const apis = fixtureApis();
  const metadata: Metadata = { type: "track", artist: "Ann/Bea", title: "Song", lengthMs: 180_000 };
  const track = (name: string) => ({ title: "Song", artist: { name }, duration: 180, isrc: name });
  apis.tidalTracksByIsrc = async (code) => code === "Ann" ? [{ ...track("Ann"), id: 1 }] : [];
  apis.deezerSearch = async () => [track("Ann")];
  assert.deepEqual(await lookFor("tidal", { ...metadata, isrc: "Group" }, apis), { kind: "missing" });
  apis.deezerSearch = async () => [track("Ann"), track("Ann/Bea")];
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "missing" });
});

test("SoundCloud cannot use a much longer recording as the match or as evidence of a group", async () => {
  const apis = fixtureApis();
  const song: Metadata = { title: "Song", artist: "Ann/Bea", type: "track", lengthMs: 180_000 };
  const solo = { title: "Song", duration: 180_000, user: { username: "Ann" }, permalink_url: "https://soundcloud.com/ann/song" };
  const duo = { title: "Song", duration: 360_000, user: { username: "Ann/Bea" }, permalink_url: "https://soundcloud.com/duo/song" };
  apis.soundCloudSearch = async () => [solo, duo];
  assert.deepEqual(await lookFor("soundcloud", song, apis), { kind: "found", url: solo.permalink_url });
  apis.soundCloudSearch = async () => [duo];
  assert.deepEqual(await lookFor("soundcloud", song, apis), { kind: "missing" });
  for (const duration of [0, 172_000, 188_000]) {
    apis.soundCloudSearch = async () => [{ ...duo, duration }];
    assert.deepEqual(await lookFor("soundcloud", song, apis), { kind: "found", url: duo.permalink_url });
  }
  apis.soundCloudSearch = async () => [duo];
  assert.deepEqual(await lookFor("soundcloud", { ...song, type: "album" }, apis), { kind: "found", url: duo.permalink_url });
  assert.deepEqual(await lookFor("soundcloud", { ...song, lengthMs: undefined }, apis), { kind: "found", url: duo.permalink_url });
});

test("a TIDAL album needs the whole credit from Deezer even under a solo artist's barcode", async () => {
  const apis = fixtureApis();
  const metadata: Metadata = { type: "album", title: "Album", artist: "Ann/Bea" };
  const album = (id: number, name: string) => ({ id, title: "Album", artist: { name }, artists: [{ name }] });
  const solo = album(1, "Ann");
  const group = album(2, "Ann/Bea");
  apis.deezerSearch = async () => [solo, group];
  apis.deezer = async (path) => ({ upc: path });
  apis.tidalAlbumsByUpc = async () => [solo];
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "missing" });
  apis.deezer = async (path) => path === "album/2" ? undefined : { upc: path };
  apis.tidalAlbumsByUpc = async () => [solo, group];
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "found", url: "https://tidal.com/browse/album/2" });
  const asked: string[] = [];
  apis.deezer = async () => ({ upc: "shared" });
  apis.tidalAlbumsByUpc = async (upc) => { asked.push(upc); return [solo]; };
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "missing" });
  assert.deepEqual(asked, ["shared"]);
  apis.deezerSearch = async () => [solo];
  apis.tidalAlbumsByUpc = async () => [solo];
  assert.deepEqual(await lookFor("tidal", { ...metadata, upc: "own" }, apis), { kind: "missing" });
});

test("a TIDAL result with no usable id is neither evidence nor playable", async () => {
  const apis = fixtureApis();
  const solo = { id: 7, title: "Song", artist: { name: "Ann" }, artists: [{ name: "Ann" }], isrc: "A" };
  apis.deezerSearch = async () => [solo];
  apis.deezer = async () => ({ upc: "100" });
  for (const id of [undefined, null, "name", 0, -1, 1.5, Number.MAX_SAFE_INTEGER + 1]) {
    const invalid = { ...solo, id, artists: [{ name: "Ann/Bea" }], popularity: 95 };
    apis.tidalAlbumsByUpc = apis.tidalTracksByIsrc = async () => [invalid, solo];
    for (const type of ["track", "album"] as const) {
      assert.deepEqual(await lookFor("tidal", { type, title: "Song", artist: "Ann/Bea" }, apis),
        { kind: "found", url: "https://tidal.com/browse/" + type + "/7" });
    }
  }
});

test("ListenBrainz can return blank track IDs beside real ones", async () => {
  const api = (reply: object) => new Apis(internet([
    ["https://labs.api.listenbrainz.org/", JSON.stringify([reply])],
  ]).fetch, "US");
  const tracks = api({ spotify_track_ids: ["first", "", "  ", null, "second"] });
  assert.deepEqual(await tracks.spotifyIds("Song", "Artist"), ["first", "second"]);
  await assert.rejects(api({}).spotifyIds("Song", "Artist"), /Missing Spotify track IDs/);
});

test("TIDAL checks only the band's release codes before trying the ones filed under a member", async () => {
  const apis = fixtureApis();
  const metadata: Metadata = { type: "album", title: "Record", artist: "AC/DC" };
  const album = (id: number, name: string) => ({ id, title: "Record", artist: { name }, artists: [{ name }] });
  const member = album(1, "DC");
  const band = album(2, "AC/DC");
  const asked: string[] = [];
  apis.deezer = async (path) => { asked.push(path); return { upc: path }; };
  apis.tidalAlbumsByUpc = async (upc) => upc === "album/2" ? [band] : [member];
  apis.deezerSearch = async () => [album(3, "Other"), member, band];
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "found", url: "https://tidal.com/browse/album/2" });
  assert.deepEqual(asked, ["album/2"]);
  asked.length = 0;
  apis.deezerSearch = async () => [album(3, "Other"), member];
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "missing" });
  assert.deepEqual(asked, ["album/1"]);
});

test("a Deezer result by half a band can supply the band's recording code but never a conflicting edition", async () => {
  const apis = fixtureApis();
  const metadata: Metadata = { type: "track", title: "Record", artist: "AC/DC", explicit: false };
  const track = (name: string, isrc: string) => ({ title: "Record", artist: { name }, isrc, duration: 180 });
  apis.deezerSearch = async () => [
    track("Other", "other"),
    { ...track("AC/DC", "explicit"), explicit_lyrics: true },
    { ...track("DC", "solo"), explicit_lyrics: false },
  ];
  const asked: string[] = [];
  apis.tidalTracksByIsrc = async (code) => {
    asked.push(code);
    return [{ ...track("DC", code), id: 1 }];
  };
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "missing" });
  assert.deepEqual(asked, ["solo"]);
  apis.tidalTracksByIsrc = async (code) => [{ ...track("AC/DC", code), id: 2 }];
  assert.deepEqual(await lookFor("tidal", metadata, apis), { kind: "found", url: "https://tidal.com/browse/track/2" });
});

test("a guest's TIDAL release alone cannot stand in for the known band", async () => {
  const apis = fixtureApis();
  const guest = { id: 1, title: "Record", artist: { name: "Guest" }, artists: [{ name: "Guest" }], isrc: "AB1" };
  apis.deezerSearch = async () => [guest];
  apis.deezer = async () => ({ upc: "0123" });
  apis.tidalAlbumsByUpc = async () => [guest];
  apis.tidalTracksByIsrc = async () => [guest];
  for (const type of ["track", "album"] as const) {
    assert.deepEqual(await lookFor("tidal", { type, title: "Record", artist: "AC/DC feat. Guest" }, apis),
      { kind: "missing" }, type);
  }
});

test("TIDAL spends the three lookups on a known band's credits before the solo releases", async () => {
  const apis = fixtureApis();
  const row = (id: number, name: string) => ({ id, isrc: String(id), title: "Record", artist: { name }, artists: [{ name }] });
  const member = row(1, "DC");
  const band = row(4, "AC/DC feat. Guest");
  const asked: string[] = [];
  const lookup = async (code: string) => {
    asked.push(code);
    return [code === "4" ? band : member];
  };
  apis.tidalTracksByIsrc = lookup;
  apis.tidalAlbumsByUpc = lookup;
  apis.deezer = async (path) => ({ upc: path.split("/")[1] });
  for (const type of ["track", "album"] as const) {
    asked.length = 0;
    apis.deezerSearch = async () => [member, row(2, "AC"), row(3, "DC"), row(4, "AC/DC×Guest")];
    assert.deepEqual(await lookFor("tidal", { type, title: "Record", artist: "AC/DC" }, apis),
      { kind: "found", url: `https://tidal.com/browse/${type}/4` });
    assert.deepEqual(asked, ["4"]);
  }
});
