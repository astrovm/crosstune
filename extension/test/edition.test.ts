// An album link opens its own edition on TIDAL, explicit or clean, from each link that says which (Issue #1368). What
// Deezer, TIDAL, Apple and Spotify answered for Kendrick Lamar's DAMN. on 2026-12-06, trimmed: Deezer's search lists the
// explicit edition first, so before this every link opened it.

import assert from "node:assert/strict";
import { test } from "node:test";
import { decide, type Decision } from "../src/destination.ts";
import * as parse from "../src/parsers.ts";
import { fixture, internet, type Answer, type Internet } from "./support.ts";

const CLEAN: Decision = { kind: "go", how: "exact", url: "https://tidal.com/browse/album/72694621" };
const EXPLICIT: Decision = { kind: "go", how: "exact", url: "https://tidal.com/browse/album/72694579" };
const UPC_CLEAN = "602557608724";
const UPC_EXPLICIT = "602557608717";
const SPOTIFY = "https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY";
const SPOTIFY_CLEAN = "https://open.spotify.com/album/0bLXUfNT34mna9aXq8ex68";
const APPLE_CLEAN = "https://music.apple.com/us/album/damn/1440881722";
const EMBED = fixture("spotify-embed-album-damn.html");
const NOTHING_ON_TIDAL = JSON.stringify({ limit: 10, offset: 0, totalNumberOfItems: 0, items: [] });

/** The services as they answered for DAMN.; [tidal] can answer a barcode otherwise, and [embed] stand in for Spotify's page. */
function damn(tidal: Record<string, string | "unreachable"> = {}, embed = EMBED): Internet {
  return internet(damnRoutes(tidal, embed));
}

function damnRoutes(tidal: Record<string, string | "unreachable"> = {}, embed = EMBED): Parameters<typeof internet>[0] {
  return [
    ["https://api.deezer.com/album/39941941", fixture("deezer-album-damn-clean.json")],
    ["https://api.deezer.com/album/39949511", fixture("deezer-album-damn-explicit.json")],
    ["https://api.deezer.com/search/album", fixture("deezer-search-album-damn.json")],
    ["https://itunes.apple.com/lookup?id=1440881722&", fixture("itunes-lookup-album-damn-clean.json")],
    ["https://itunes.apple.com/lookup?id=1440881047&", fixture("itunes-lookup-album-damn-explicit.json")],
    ["https://open.spotify.com/embed/album/4eLPsYPBmXABThSJ821sqY", embed],
    ["https://open.spotify.com/embed/album/0bLXUfNT34mna9aXq8ex68", fixture("spotify-embed-album-damn-clean.html")],
    [/^https:\/\/api\.tidal\.com\/v1\/albums\?upc=/, (url) => {
      const upc = new URL(url).searchParams.get("upc") ?? "";
      return tidal[upc] ?? (upc === UPC_CLEAN ? fixture("tidal-albums-upc-damn-clean.json")
        : upc === UPC_EXPLICIT ? fixture("tidal-albums-upc-damn-explicit.json") : NOTHING_ON_TIDAL);
    }],
  ];
}

function onTidal(url: string, net: Internet): Promise<Decision> {
  return decide(url, "tidal", { fetch: net.fetch, country: "US" });
}

/** The barcodes asked of TIDAL, in any order, as they're asked at once. */
function barcodes(net: Internet): string[] {
  return net.asked.filter((url) => new URL(url).host === "api.tidal.com").map((url) => new URL(url).searchParams.get("upc") ?? "").sort();
}

function searched(net: Internet): boolean {
  return net.asked.some((url) => url.startsWith("https://api.deezer.com/search/"));
}

test("a Deezer album opens the edition of its own barcode, with no search", async () => {
  const clean = damn();
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39941941", clean), CLEAN);
  assert.deepEqual(barcodes(clean), [UPC_CLEAN]);
  assert.ok(!searched(clean));
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39949511", damn()), EXPLICIT);
});

test("the clean Apple album opens its clean Deezer edition even when the explicit one comes first", async () => {
  for (const [source, album] of [[APPLE_CLEAN, "39941941"], ["https://music.apple.com/us/album/damn/1440881047", "39949511"]] as const) {
    const net = damn();
    assert.deepEqual(await decide(source, "deezer", { fetch: net.fetch, country: "US" }), {
      kind: "go", how: "exact", url: `https://www.deezer.com/album/${album}`,
    });
    assert.deepEqual(barcodes(net), []);
  }
});

test("an Apple album opens the edition Apple says it is", async () => {
  assert.deepEqual(await onTidal("https://music.apple.com/us/album/damn/1440881722", damn()), CLEAN);
  assert.deepEqual(await onTidal("https://music.apple.com/us/album/damn/1440881047", damn()), EXPLICIT);
});

test("a Spotify album opens the edition its songs say it is", async () => {
  // Spotify calls the album itself not explicit, but 13 of its 14 songs explicit.
  assert.deepEqual(await onTidal(SPOTIFY, damn()), EXPLICIT);
  // Its clean edition calls none of its 14 explicit.
  assert.deepEqual(await onTidal(SPOTIFY_CLEAN, damn()), CLEAN);
});

test("a link that says no edition keeps Deezer's order", async () => {
  // Made up: Deezer's search with the explicit edition first and another DAMN. after it that says no edition, and a
  // Spotify album with no songs listed.
  const net = internet([
    ["https://open.spotify.com/embed/album/4eLPsYPBmXABThSJ821sqY", EMBED.replace(/"trackList": \[.*\]/s, '"trackList": []')],
    ["https://api.deezer.com/search/album", JSON.stringify({ data: [
      { id: 39949511, title: "DAMN.", explicit_lyrics: true, artist: { name: "Kendrick Lamar" } },
      { id: 1, title: "DAMN.", artist: { name: "Kendrick Lamar" } },
    ] })],
    ["https://api.deezer.com/album/39949511", fixture("deezer-album-damn-explicit.json")],
    ["https://api.deezer.com/album/1", JSON.stringify({ id: 1, upc: "000000000001" })],
    [`https://api.tidal.com/v1/albums?upc=${UPC_EXPLICIT}&`, fixture("tidal-albums-upc-damn-explicit.json")],
    ["https://api.tidal.com/v1/albums?upc=000000000001&", JSON.stringify({ items: [{ id: 1, title: "DAMN.", artists: [{ name: "Kendrick Lamar" }] }] })],
  ]);
  assert.deepEqual(await onTidal(SPOTIFY, net), EXPLICIT);
});

test("a Deezer album whose barcode TIDAL lacks is found by its name", async () => {
  // Made up: TIDAL without the clean edition. The search asks it first, then opens the other edition, not TIDAL's search.
  const net = damn({ [UPC_CLEAN]: NOTHING_ON_TIDAL });
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39941941", net), EXPLICIT);
  assert.ok(searched(net));
  assert.deepEqual([...new Set(barcodes(net))], [UPC_CLEAN, UPC_EXPLICIT].sort());
});

test("TIDAL failing for a Deezer album's own barcode is passed over for its name, and no answer when that finds no better", async () => {
  // Made up: TIDAL failing for the clean edition's barcode, and a clean reissue of it under another, which opens.
  const reissue = internet([
    ["https://api.deezer.com/album/39941941", fixture("deezer-album-damn-clean.json")],
    ["https://api.deezer.com/search/album", deezerAlbums([{ id: 39941941, explicit_lyrics: false }, { id: 1, explicit_lyrics: false }])],
    ["https://api.deezer.com/album/1", JSON.stringify({ id: 1, upc: "000000000001" })],
    [`https://api.tidal.com/v1/albums?upc=${UPC_CLEAN}&`, "unreachable"],
    ["https://api.tidal.com/v1/albums?upc=000000000001&", tidalAlbums([{ id: 1, explicit: false }])],
  ]);
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39941941", reissue), { kind: "go", how: "exact", url: "https://tidal.com/browse/album/1" });
  // Only the explicit edition found, of the two TIDAL was asked for, isn't the album: the one that failed may have been it.
  const explicitOnly = damn({ [UPC_CLEAN]: "unreachable" });
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39941941", explicitOnly), { kind: "leave" });
  assert.ok(searched(explicitOnly));
  // Nothing by its name either is no answer too.
  const none = internet([
    ["https://api.deezer.com/album/39941941", fixture("deezer-album-damn-clean.json")],
    ["https://api.deezer.com/search/album", JSON.stringify({ data: [] })],
    [`https://api.tidal.com/v1/albums?upc=${UPC_CLEAN}&`, "unreachable"],
  ]);
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39941941", none), { kind: "leave" });
});

test("an album's edition comes only after its shape: a single of its name isn't the album", async () => {
  // Made up, as Prince's Purple Rain: Deezer lists the album, which it calls explicit, then a two-song single of its name
  // it calls clean, and TIDAL agrees. A clean link that TIDAL hasn't by its barcode opens the album, not the single.
  const net = internet([
    ["https://api.deezer.com/album/100", JSON.stringify({ id: 100, title: "Purple Rain", artist: { name: "Prince" }, explicit_lyrics: false, upc: "100" })],
    ["https://api.deezer.com/search/album", JSON.stringify({ data: [
      { id: 101, title: "Purple Rain", artist: { name: "Prince" }, record_type: "album", nb_tracks: 9, explicit_lyrics: true },
      { id: 102, title: "Purple Rain", artist: { name: "Prince" }, record_type: "single", nb_tracks: 2, explicit_lyrics: false },
    ] })],
    ["https://api.deezer.com/album/101", JSON.stringify({ id: 101, upc: "101" })],
    ["https://api.deezer.com/album/102", JSON.stringify({ id: 102, upc: "102" })],
    ["https://api.tidal.com/v1/albums?upc=100&", NOTHING_ON_TIDAL],
    ["https://api.tidal.com/v1/albums?upc=101&", JSON.stringify({ items: [{ id: 101, title: "Purple Rain", explicit: true, artists: [{ name: "Prince" }] }] })],
    ["https://api.tidal.com/v1/albums?upc=102&", JSON.stringify({ items: [{ id: 102, title: "Purple Rain", explicit: false, artists: [{ name: "Prince" }] }] })],
  ]);
  assert.deepEqual(await onTidal("https://www.deezer.com/album/100", net), { kind: "go", how: "exact", url: "https://tidal.com/browse/album/101" });
});

test("by its name, an album TIDAL says is the link's edition opens over one it doesn't say of, and that over the other edition", async () => {
  // Made up: Deezer's search with two DAMN.s of one shape that don't say their edition, each under its own barcode.
  const byName = (first: Answer, second: Answer, search = deezerAlbums([{ id: 1 }, { id: 2 }])) => internet([
    ["https://itunes.apple.com/lookup?id=1440881722&", fixture("itunes-lookup-album-damn-clean.json")],
    ["https://api.deezer.com/search/album", search],
    ["https://api.deezer.com/album/1", JSON.stringify({ id: 1, upc: "1" })],
    ["https://api.deezer.com/album/2", JSON.stringify({ id: 2, upc: "2" })],
    ["https://api.tidal.com/v1/albums?upc=1&", first],
    ["https://api.tidal.com/v1/albums?upc=2&", second],
  ]);
  const found = (id: number): Decision => ({ kind: "go", how: "exact", url: `https://tidal.com/browse/album/${id}` });
  const explicit = tidalAlbums([{ id: 1, explicit: true }]);
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName(explicit, tidalAlbums([{ id: 2, explicit: false }]))), found(2));
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName(explicit, tidalAlbums([{ id: 2 }]))), found(2));
  // Of two that say nothing, the likeliest.
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName(tidalAlbums([{ id: 1 }]), tidalAlbums([{ id: 2 }]))), found(1));
  // The other edition opens only when none failed, as the one that did may have been the link's.
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName(explicit, NOTHING_ON_TIDAL)), found(1));
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName(explicit, "unreachable")), { kind: "leave" });
  // One that fails is passed over for one that doesn't say, as before.
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName("unreachable", tidalAlbums([{ id: 2 }]))), found(2));
  // Another shape waits for the one before it: the other edition of the likelier shape opens over the clean single after it.
  const single = deezerAlbums([{ id: 1 }, { id: 2, record_type: "single", nb_tracks: 2 }]);
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName(explicit, tidalAlbums([{ id: 2, explicit: false }]), single)), found(1));
  // Under one barcode, TIDAL's of the link's edition opens over its more played other one.
  const both = tidalAlbums([{ id: 1, explicit: true, popularity: 90 }, { id: 3, explicit: false, popularity: 10 }]);
  assert.deepEqual(await onTidal(APPLE_CLEAN, byName(both, NOTHING_ON_TIDAL)), found(3));
});

test("the other edition opens after the link's own barcode only when nothing failed and nothing better is found", async () => {
  const deezerClean = "https://www.deezer.com/album/39941941";
  const net = (search: string, tidal: Record<string, string | "unreachable">) => internet([
    ["https://api.deezer.com/search/album", search],
    ["https://api.deezer.com/album/1", JSON.stringify({ id: 1, upc: "000000000001" })],
    ["https://api.tidal.com/v1/albums?upc=000000000001&", tidalAlbums([{ id: 1, explicit: false }])],
    ...damnRoutes(tidal),
  ]);
  const explicitOnly = deezerAlbums([{ id: 39949511, explicit_lyrics: true }]);
  // TIDAL failing for the clean edition's barcode, and Deezer's search finding only the explicit one: no answer.
  assert.deepEqual(await onTidal(deezerClean, net(explicitOnly, { [UPC_CLEAN]: "unreachable" })), { kind: "leave" });
  // Made up: TIDAL with only the explicit edition under the clean one's barcode. A clean reissue by the name opens.
  const underClean = { [UPC_CLEAN]: tidalAlbums([{ id: 5, explicit: true }]) };
  const withReissue = deezerAlbums([{ id: 39949511, explicit_lyrics: true }, { id: 1, explicit_lyrics: false }]);
  assert.deepEqual(await onTidal(deezerClean, net(withReissue, underClean)), { kind: "go", how: "exact", url: "https://tidal.com/browse/album/1" });
  // With only the explicit edition by the name too, the link's own barcode's opens, as no lookup failed; not when one did.
  assert.deepEqual(await onTidal(deezerClean, net(explicitOnly, underClean)), { kind: "go", how: "exact", url: "https://tidal.com/browse/album/5" });
  assert.deepEqual(await onTidal(deezerClean, net(explicitOnly, { ...underClean, [UPC_EXPLICIT]: "unreachable" })), { kind: "leave" });
});

test("Deezer's order of releases stays, and the link's edition of one shape is waited for after another", async () => {
  // Made up: DAMN.s that don't say their edition on Deezer unless given, each id under its own barcode, as TIDAL has them.
  const net = (search: string) => internet([
    ["https://itunes.apple.com/lookup?id=1440881722&", fixture("itunes-lookup-album-damn-clean.json")],
    ["https://api.deezer.com/search/album", search],
    [/^https:\/\/api\.deezer\.com\/album\//, (url) => JSON.stringify({ upc: url.split("/").at(-1)?.split("?")[0] })],
    [/^https:\/\/api\.tidal\.com\//, (url) => ({
      "1": NOTHING_ON_TIDAL, "2": tidalAlbums([{ id: 2 }]), "3": tidalAlbums([{ id: 3, explicit: false }]),
      "4": tidalAlbums([{ id: 4, explicit: true }]), "5": tidalAlbums([{ id: 5, explicit: false }]),
    })[new URL(url).searchParams.get("upc") ?? ""] ?? NOTHING_ON_TIDAL],
  ]);
  const found = (id: number): Decision => ({ kind: "go", how: "exact", url: `https://tidal.com/browse/album/${id}` });
  // After a deluxe TIDAL lacks, the 14-song one opens, not the clean deluxe Deezer lists after it.
  assert.deepEqual(await onTidal(APPLE_CLEAN, net(deezerAlbums([{ id: 1, nb_tracks: 35 }, { id: 2 }, { id: 3, nb_tracks: 35, explicit_lyrics: false }]))), found(2));
  // The 14-song explicit one waits for the clean one of its shape after it.
  assert.deepEqual(await onTidal(APPLE_CLEAN, net(deezerAlbums([{ id: 1, nb_tracks: 35 }, { id: 4 }, { id: 5 }]))), found(5));
});

test("the link's edition of the first found shape is looked for past another shape, and Deezer's order of kinds stays", async () => {
  // Made up: Deezer lists an explicit 14-song DAMN., a 35-song deluxe, then a clean 14-song one, and TIDAL has each as that
  // edition, and the clean link's own barcode only as the explicit one. The clean one opens, for a link with a barcode or without.
  const search = deezerAlbums([{ id: 4, explicit_lyrics: true }, { id: 3, nb_tracks: 35, explicit_lyrics: false }, { id: 5, explicit_lyrics: false }]);
  const tidal = {
    [UPC_CLEAN]: tidalAlbums([{ id: 9, explicit: true }]), "4": tidalAlbums([{ id: 4, explicit: true }]),
    "3": tidalAlbums([{ id: 3, explicit: false }]), "5": tidalAlbums([{ id: 5, explicit: false }]),
  };
  const net = () => internet([
    ["https://api.deezer.com/search/album", search],
    [/^https:\/\/api\.deezer\.com\/album\/[345]\b/, (url) => JSON.stringify({ upc: url.split("/").at(-1)?.split("?")[0] })],
    ...damnRoutes(tidal),
  ]);
  const found = (id: number): Decision => ({ kind: "go", how: "exact", url: `https://tidal.com/browse/album/${id}` });
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39941941", net()), found(5));
  assert.deepEqual(await onTidal(APPLE_CLEAN, net()), found(5));
  // A 10-song album Deezer lists first opens over a single of its name after it: the extension doesn't sort by song count.
  const single = internet([
    ["https://api.deezer.com/search/album", deezerAlbums([{ id: 3, nb_tracks: 10 }, { id: 5, nb_tracks: 9, record_type: "single" }])],
    [/^https:\/\/api\.deezer\.com\/album\/[35]\b/, (url) => JSON.stringify({ upc: url.split("/").at(-1)?.split("?")[0] })],
    ...damnRoutes(tidal),
  ]);
  assert.deepEqual(await onTidal(APPLE_CLEAN, single), found(3));
});

test("the link's edition found first isn't held up by the rest", async () => {
  // Deezer busy for the explicit edition's page fails the lookup only when the clean one wasn't found before it.
  const busy = JSON.stringify({ error: { type: "Exception", message: "Quota limit exceeded", code: 4 } });
  const net = internet([
    ["https://api.deezer.com/album/39949511", busy],
    ...damnRoutes(),
  ]);
  assert.deepEqual(await onTidal(APPLE_CLEAN, net), CLEAN);
  const before = internet([["https://api.deezer.com/album/39941941", busy], ...damnRoutes()]);
  assert.deepEqual(await onTidal(APPLE_CLEAN, before), { kind: "leave" });
});

/** Deezer's search answering DAMN.s of one shape, each with what [albums] says. */
function deezerAlbums(albums: object[]): string {
  return JSON.stringify({ data: albums.map((album) => ({ title: "DAMN.", artist: { name: "Kendrick Lamar" }, record_type: "album", nb_tracks: 14, ...album })) });
}

/** TIDAL answering a barcode with DAMN.s, each with what [albums] says. */
function tidalAlbums(albums: object[]): string {
  return JSON.stringify({ items: albums.map((album) => ({ title: "DAMN.", artists: [{ name: "Kendrick Lamar" }], ...album })) });
}

test("each album link says its edition where its service does", () => {
  const deezer = (name: string) => parse.deezer(JSON.parse(fixture(name)), "album");
  assert.deepEqual(deezer("deezer-album-damn-clean.json"), { title: "DAMN.", artist: "Kendrick Lamar", type: "album", explicit: false, upc: UPC_CLEAN });
  assert.deepEqual(deezer("deezer-album-damn-explicit.json"), { title: "DAMN.", artist: "Kendrick Lamar", type: "album", explicit: true, upc: UPC_EXPLICIT });
  // A barcode is read without the spaces around it; a blank one, or an edition not said as true or false, is none.
  assert.deepEqual(parse.deezer({ title: "DAMN.", upc: " 1\n", explicit_lyrics: "no" }, "album"), { title: "DAMN.", artist: "", type: "album", upc: "1" });
  assert.deepEqual(parse.deezer({ title: "DAMN.", upc: " " }, "album"), { title: "DAMN.", artist: "", type: "album" });
  // A barcode given as a number isn't read, as the app doesn't: it would have lost its leading zeros.
  assert.deepEqual(parse.deezer({ title: "DAMN.", upc: 602557608724 }, "album"), { title: "DAMN.", artist: "", type: "album" });
  // Only an album's: a song is found by its own code.
  assert.deepEqual(parse.deezer({ title: "DNA.", explicit_lyrics: true, upc: "1" }, "track"), { title: "DNA.", artist: "", type: "track", explicit: true });

  const apple = (name: string) => parse.appleMusic(JSON.parse(fixture(name)), "album")?.explicit;
  assert.equal(apple("itunes-lookup-album-damn-clean.json"), false);
  assert.equal(apple("itunes-lookup-album-damn-explicit.json"), true);
  const explicitness = (value: string) =>
    parse.appleMusic({ results: [{ collectionName: "A", artistName: "B", collectionExplicitness: value }] }, "album");
  assert.equal(explicitness("notExplicit")?.explicit, false);
  assert.deepEqual(explicitness("unknown"), { title: "A", artist: "B", type: "album" });
  assert.equal(parse.appleMusic(JSON.parse(fixture("itunes-lookup-album-damn-explicit.json")), "track")?.explicit, undefined);

  const cleanSong = '"isExplicit": false';
  const clean = fixture("spotify-embed-album-damn-clean.html");
  assert.equal(parse.spotify(EMBED, "album")?.explicit, true);
  assert.equal(parse.spotify(clean, "album")?.explicit, false);
  // One explicit song makes the album explicit, wherever it is; Spotify's word on the album itself, which comes first, counts for nothing.
  const lastSong = clean.lastIndexOf(cleanSong);
  assert.equal(parse.spotify(`${clean.slice(0, lastSong)}"isExplicit": true${clean.slice(lastSong + cleanSong.length)}`, "album")?.explicit, true);
  assert.equal(parse.spotify(clean.replace(cleanSong, '"isExplicit": true'), "album")?.explicit, false);
  // That none is explicit says it's clean only when each song says so, and the page lists them all: 100 is as many as
  // it lists, so an album of more may have more after them.
  const listing = (songs: unknown[]) => parse.spotify(EMBED.replace(/"trackList": \[.*\]/s, `"trackList": ${JSON.stringify(songs)}`), "album")?.explicit;
  const song = (isExplicit: unknown) => ({ title: "DNA.", isExplicit });
  assert.equal(listing([song(false), song(undefined)]), undefined);
  assert.equal(listing([null]), undefined);
  assert.equal(listing([song("true")]), undefined);
  assert.equal(listing([song(false), song("true"), song(true)]), true);
  assert.equal(listing(Array.from({ length: 99 }, () => song(false))), false);
  assert.equal(listing(Array.from({ length: 100 }, () => song(false))), undefined);
  assert.equal(listing([...Array.from({ length: 99 }, () => song(false)), song(true)]), true);
  // No songs listed says nothing, and a song or a playlist has no edition.
  assert.deepEqual(parse.spotify(EMBED.replace(/"trackList": \[.*\]/s, '"trackList": []'), "album"), { title: "DAMN.", artist: "Kendrick Lamar", type: "album" });
  assert.equal(parse.spotify(EMBED, "playlist")?.explicit, undefined);
});

const SONG = "https://www.deezer.com/track/123";
const cleanSong = { title: "Song", artist: { name: "Band" }, duration: 186, explicit_lyrics: false, isrc: "US0000000001" };
const explicitSong = { ...cleanSong, explicit_lyrics: true, isrc: "US0000000002" };
const cleanCopy = { id: 1, title: "Song", artists: [{ name: "Band" }], duration: 186, explicit: false, popularity: 10 };
const explicitCopy = { ...cleanCopy, id: 2, explicit: true, popularity: 90 };
const trackOnTidal = (id: number): Decision => ({ kind: "go", how: "exact", url: `https://tidal.com/browse/track/${id}` });

function recordings(own: Answer, reissue: object[] = [], source: object = cleanSong): Internet {
  return internet([
    ["https://api.deezer.com/track/123", JSON.stringify(source)],
    ["https://api.deezer.com/search/track", JSON.stringify({ data: [explicitSong, cleanSong, { ...cleanSong, isrc: "US0000000003" }] })],
    ["https://api.tidal.com/v1/tracks?isrc=US0000000001&", own],
    ["https://api.tidal.com/v1/tracks?isrc=US0000000002&", JSON.stringify({ items: [explicitCopy] })],
    ["https://api.tidal.com/v1/tracks?isrc=US0000000003&", JSON.stringify({ items: reissue })],
  ]);
}

test("a Deezer song opens its own recording on TIDAL without searching by name", async () => {
  const net = recordings(JSON.stringify({ items: [explicitCopy, cleanCopy] }), [], { ...cleanSong, isrc: " US0000000001 " });
  assert.deepEqual(await onTidal(SONG, net), trackOnTidal(1));
  assert.ok(!searched(net));
  assert.deepEqual(net.asked.map((url) => new URL(url).searchParams.get("isrc")), [null, cleanSong.isrc]);
});

test("a song missing under its ISRC can open another release of its edition, never the other edition", async () => {
  const other = JSON.stringify({ items: [explicitCopy, { ...explicitCopy, explicit: null, isrc: explicitSong.isrc }, { ...cleanCopy, id: 4, duration: 300 }] });
  const longer = [{ ...cleanCopy, duration: 300 }];
  assert.deepEqual(await onTidal(SONG, recordings(other, longer)), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Song%20Band" });
  assert.deepEqual(await onTidal(SONG, recordings("unreachable", longer)), { kind: "leave" });
  const net = recordings(other, [explicitCopy, cleanCopy]);
  assert.deepEqual(await onTidal(SONG, net), trackOnTidal(1));
  assert.equal(net.asked.filter((url) => new URL(url).searchParams.get("isrc") === cleanSong.isrc).length, 1);
  assert.deepEqual(await onTidal(SONG, recordings(other)), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Song%20Band" });
  assert.deepEqual(await onTidal(SONG, recordings("unreachable")), { kind: "leave" });
  assert.deepEqual(await onTidal(SONG, recordings("unreachable", [cleanCopy])), trackOnTidal(1));
  assert.deepEqual(await onTidal(SONG, recordings(other, [cleanCopy], { ...cleanSong, isrc: "" })), trackOnTidal(1));
});

test("a whole AC/DC credit on Deezer or TIDAL rules out a more popular Back In Black by DC", async () => {
  const track = (name: string) => ({ title: "Back In Black", artist: { name }, duration: 255 });
  const copy = (id: number, name: string, popularity: number) => ({ ...track(name), id, popularity });
  const band = copy(1, "AC/DC", 10);
  const other = copy(2, "DC", 90);
  const find = (name: string, first: object[], second: object[], credit = "AC/DC", part = "DC") => onTidal(SONG, internet([
    ["https://api.deezer.com/track/123", JSON.stringify(track(credit))],
    ["https://api.deezer.com/search/track", JSON.stringify({ data: [{ ...track(part), isrc: "A" }, { ...track(name), isrc: "B" }] })],
    ["https://api.tidal.com/v1/tracks?isrc=A&", JSON.stringify({ items: first })],
    ["https://api.tidal.com/v1/tracks?isrc=B&", JSON.stringify({ items: second })],
  ]));
  assert.deepEqual(await find("AC/DC", [other], [other, band]), trackOnTidal(1));
  assert.deepEqual(await find("AC/DC", [other, band], []), trackOnTidal(1));
  assert.deepEqual(await find("AC/DC", [other], [other, copy(3, "MAC/DC", 80), copy(1, "AC / DC & Guest", 10)]), trackOnTidal(1));
  assert.deepEqual(await find("AC/DC", [other], [other]), { kind: "go", how: "search", url: "https://listen.tidal.com/search?q=Back%20In%20Black%20AC%2FDC" });
  assert.deepEqual(await find("AC", [other], [band]), trackOnTidal(1));
  assert.deepEqual(await find("AC", [other], [{ ...band, duration: 300 }]), trackOnTidal(1));
  // A longer take alone can't prove that a credit such as Ann/Bea names one band.
  assert.deepEqual(await find("Ann", [copy(2, "Bea", 90)], [{ ...copy(1, "Ann/Bea", 10), duration: 300 }], "Ann/Bea", "Bea"), trackOnTidal(2));
});
