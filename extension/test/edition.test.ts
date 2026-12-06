// An album link opens its own edition on TIDAL, explicit or clean, from each link that says which (Issue #1368). What
// Deezer, TIDAL, Apple and Spotify answered for Kendrick Lamar's DAMN. on 2026-12-06, trimmed: Deezer's search lists the
// explicit edition first, so before this every link opened it.

import assert from "node:assert/strict";
import { test } from "node:test";
import { decide, type Decision } from "../src/destination.ts";
import * as parse from "../src/parsers.ts";
import { fixture, internet, type Internet } from "./support.ts";

const CLEAN: Decision = { kind: "go", how: "exact", url: "https://tidal.com/browse/album/72694621" };
const EXPLICIT: Decision = { kind: "go", how: "exact", url: "https://tidal.com/browse/album/72694579" };
const UPC_CLEAN = "602557608724";
const UPC_EXPLICIT = "602557608717";
const SPOTIFY = "https://open.spotify.com/album/4eLPsYPBmXABThSJ821sqY";
const EMBED = fixture("spotify-embed-album-damn.html");
const NOTHING_ON_TIDAL = JSON.stringify({ limit: 10, offset: 0, totalNumberOfItems: 0, items: [] });

/** The services as they answered for DAMN.; [tidal] can answer a barcode otherwise, and [embed] stand in for Spotify's page. */
function damn(tidal: Record<string, string | "unreachable"> = {}, embed = EMBED): Internet {
  return internet([
    ["https://api.deezer.com/album/39941941", fixture("deezer-album-damn-clean.json")],
    ["https://api.deezer.com/album/39949511", fixture("deezer-album-damn-explicit.json")],
    ["https://api.deezer.com/search/album", fixture("deezer-search-album-damn.json")],
    ["https://itunes.apple.com/lookup?id=1440881722&", fixture("itunes-lookup-album-damn-clean.json")],
    ["https://itunes.apple.com/lookup?id=1440881047&", fixture("itunes-lookup-album-damn-explicit.json")],
    ["https://open.spotify.com/embed/album/4eLPsYPBmXABThSJ821sqY", embed],
    [/^https:\/\/api\.tidal\.com\/v1\/albums\?upc=/, (url) => {
      const upc = new URL(url).searchParams.get("upc") ?? "";
      return tidal[upc] ?? (upc === UPC_CLEAN ? fixture("tidal-albums-upc-damn-clean.json")
        : upc === UPC_EXPLICIT ? fixture("tidal-albums-upc-damn-explicit.json") : NOTHING_ON_TIDAL);
    }],
  ]);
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

test("an Apple album opens the edition Apple says it is", async () => {
  assert.deepEqual(await onTidal("https://music.apple.com/us/album/damn/1440881722", damn()), CLEAN);
  assert.deepEqual(await onTidal("https://music.apple.com/us/album/damn/1440881047", damn()), EXPLICIT);
});

test("a Spotify album opens the edition its songs say it is", async () => {
  // Spotify calls the album itself not explicit, but 13 of its 14 songs explicit.
  assert.deepEqual(await onTidal(SPOTIFY, damn()), EXPLICIT);
  // Made up from it: the same album with every song clean, as a clean edition is.
  assert.deepEqual(await onTidal(SPOTIFY, damn({}, EMBED.replaceAll('"isExplicit": true', '"isExplicit": false'))), CLEAN);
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

test("TIDAL failing for a Deezer album's own barcode is no answer, and nothing else is asked", async () => {
  const net = damn({ [UPC_CLEAN]: "unreachable" });
  assert.deepEqual(await onTidal("https://www.deezer.com/album/39941941", net), { kind: "leave" });
  assert.ok(!searched(net));
});

test("each album link says its edition where its service does", () => {
  const deezer = (name: string) => parse.deezer(JSON.parse(fixture(name)), "album");
  assert.deepEqual(deezer("deezer-album-damn-clean.json"), { title: "DAMN.", artist: "Kendrick Lamar", type: "album", explicit: false, upc: UPC_CLEAN });
  assert.deepEqual(deezer("deezer-album-damn-explicit.json"), { title: "DAMN.", artist: "Kendrick Lamar", type: "album", explicit: true, upc: UPC_EXPLICIT });
  // A barcode is read without the spaces around it; a blank one, or an edition not said as true or false, is none.
  assert.deepEqual(parse.deezer({ title: "DAMN.", upc: " 1\n", explicit_lyrics: "no" }, "album"), { title: "DAMN.", artist: "", type: "album", upc: "1" });
  assert.deepEqual(parse.deezer({ title: "DAMN.", upc: " " }, "album"), { title: "DAMN.", artist: "", type: "album" });
  // Only an album's: a song is found by its own code.
  assert.deepEqual(parse.deezer({ title: "DNA.", explicit_lyrics: true, upc: "1" }, "track"), { title: "DNA.", artist: "", type: "track" });

  const apple = (name: string) => parse.appleMusic(JSON.parse(fixture(name)), "album")?.explicit;
  assert.equal(apple("itunes-lookup-album-damn-clean.json"), false);
  assert.equal(apple("itunes-lookup-album-damn-explicit.json"), true);
  const explicitness = (value: string) =>
    parse.appleMusic({ results: [{ collectionName: "A", artistName: "B", collectionExplicitness: value }] }, "album");
  assert.equal(explicitness("notExplicit")?.explicit, false);
  assert.deepEqual(explicitness("unknown"), { title: "A", artist: "B", type: "album" });
  assert.equal(parse.appleMusic(JSON.parse(fixture("itunes-lookup-album-damn-explicit.json")), "track")?.explicit, undefined);

  const cleanSong = '"isExplicit": false';
  const clean = EMBED.replaceAll('"isExplicit": true', cleanSong);
  assert.equal(parse.spotify(EMBED, "album")?.explicit, true);
  assert.equal(parse.spotify(clean, "album")?.explicit, false);
  // One explicit song makes the album explicit, wherever it is; Spotify's word on the album itself, which comes first, counts for nothing.
  const lastSong = clean.lastIndexOf(cleanSong);
  assert.equal(parse.spotify(`${clean.slice(0, lastSong)}"isExplicit": true${clean.slice(lastSong + cleanSong.length)}`, "album")?.explicit, true);
  assert.equal(parse.spotify(clean.replace(cleanSong, '"isExplicit": true'), "album")?.explicit, false);
  // No songs listed says nothing, and a song or a playlist has no edition.
  assert.deepEqual(parse.spotify(EMBED.replace(/"trackList": \[.*\]/s, '"trackList": []'), "album"), { title: "DAMN.", artist: "Kendrick Lamar", type: "album" });
  assert.equal(parse.spotify(EMBED, "playlist")?.explicit, undefined);
});
