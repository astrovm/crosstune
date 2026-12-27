// The shared core's own tests are in the repository's core/ folder. These are of what TypeScript gets of it.

import assert from "node:assert/strict";
import { test } from "node:test";
import { Showing, Song, canMatch, coreInNode, fitsLength, linkOf, redirected, serviceOf, services, translatedInto, type Look, type Playing } from "../scripts/node-core.ts";
import { Work, countryIn, theCore } from "../src/core.ts";
import { DEFAULTS } from "../src/settings.ts";
import { CORE_URL, GOOGLE, LRCLIB, PLAYING, settled, sheetOf, web } from "./support.ts";

const named = (host: string, title: string, artist: string, album = "") => {
  const song = Song.of({ host, title, artist, album });
  return song === undefined ? undefined : `${song.title} / ${song.artist}`;
};

const never = () => new Work().dropped;

function songOf(change: Partial<Playing> = {}): Song {
  const song = Song.of({ ...PLAYING, ...change });
  assert.ok(song);
  return song;
}

/** A look's words, as they're shown for a recording this long. */
function shown(look: Look | undefined, lengthMs?: number): Showing {
  assert.ok(look);
  const words = new Showing(lengthMs);
  words.look();
  assert.equal(words.outcome, undefined);
  words.found(look);
  return words;
}

test("the services offered are the ones kept in people's settings, by the same names", () => {
  assert.deepEqual(services().map(({ id, name }) => [id, name]), [
    ["spotify", "Spotify"], ["youtubemusic", "YouTube Music"], ["youtube", "YouTube"], ["applemusic", "Apple Music"],
    ["deezer", "Deezer"], ["tidal", "TIDAL"], ["soundcloud", "SoundCloud"], ["amazonmusic", "Amazon Music"],
  ]);
  assert.ok(services().some(({ id }) => id === DEFAULTS.service));
});

test("a core that couldn't start is started again, and then stays", async (t) => {
  web(t);
  let isBroken = true;
  const get = async () => {
    if (isBroken) throw new Error("No storage");
    return {};
  };
  const runtime = { getURL: () => CORE_URL, getManifest: () => ({ version: "0.0.0" }) };
  Object.assign(globalThis, { chrome: { runtime, storage: { session: { get } } } });
  await assert.rejects(theCore(), /No storage/);
  isBroken = false;
  const core = await theCore();
  assert.equal(await theCore(), core);
});

test("a link says its service and what it's to", () => {
  const link = linkOf("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=x");
  assert.deepEqual([link?.service, link?.type], ["spotify", "track"]);
  assert.equal(linkOf("https://open.spotify.com/"), undefined);
  assert.equal(serviceOf("https://open.spotify.com/"), "spotify");
  assert.equal(serviceOf("https://notdeezer.com/"), undefined);
  assert.deepEqual([canMatch("deezer", "artist"), canMatch("spotify", "album"), canMatch("qobuz", "album"), canMatch("deezer", "x")], [true, false, false, false]);
  assert.equal(translatedInto("es-AR"), "es-AR");
});

test("a page's song is named as each site writes it, and anything else is no song", () => {
  assert.equal(named("open.spotify.com", "Song - Remastered 2011", "Band"), "Song - Remastered 2011 / Band");
  assert.equal(named("music.youtube.com", "Song - Part 2", "Band", "An Album"), "Song - Part 2 / Band");
  assert.equal(named("music.youtube.com", "Queen - Bohemian Rhapsody (Lyrics)", "7clouds"), "Bohemian Rhapsody / Queen");
  assert.equal(named("www.youtube.com", "Toto - Africa (Official HD Video)", "TotoVEVO"), "Africa / Toto");
  assert.equal(named("m.youtube.com", "YOASOBI「アイドル」 Official Music Video", "Ayase / YOASOBI"), "アイドル / YOASOBI");
  assert.equal(named("soundcloud.com", "Toto - Africa", "some uploader"), "Africa / Toto");
  assert.equal(named("open.spotify.com", "Band - Song", "Various Artists"), "Song / Band");
  for (const [host, title, artist] of [
    ["www.youtube.com", "A New Approach To An Ancient Linux Terminal Problem", "Brodie Robertson"],
    ["open.spotify.com", "Advertisement", ""], ["open.spotify.com", "  ", "Band"], ["open.spotify.com", "Song", "Various Artists"],
  ] as const) assert.equal(named(host, title, artist), undefined, title);
});

test("the country is the one the browser's language names, however it's written", () => {
  for (const [language, country] of [
    ["es-AR", "AR"], ["pt-br", "BR"], ["zh-Hant-TW", "TW"], ["fil-PH", "PH"], ["en-US@posix", "US"], ["en-US-POSIX", "US"],
    ["en", ""], ["es-419", ""], ["ca-valencia", ""], ["zh-Hant", ""], ["C", ""], ["", ""],
  ] as const) assert.equal(countryIn(language), country, language);
});

test("lengths within three seconds are one recording, or there's no telling they aren't", () => {
  assert.equal(fitsLength(100_000, 103_000), true);
  assert.equal(fitsLength(100_000, 103_001), false);
  assert.equal(fitsLength(103_001, 100_000), false);
  assert.equal(fitsLength(undefined, 103_001), true);
  assert.equal(fitsLength(100_000, undefined), true);
  // A stream that never ends.
  assert.equal(fitsLength(100_000, Infinity), false);
});

test("words are found, fitted to the recording, and lit where the song is", async (t) => {
  web(t, { [LRCLIB]: [sheetOf({ duration: 200, syncedLyrics: "[00:10.00]One\n[00:15.00]사랑해\n[00:20.00]" })] });
  const words = shown(await coreInNode().look(songOf({ lengthMs: 200_000 }), never()), 200_000);
  assert.deepEqual([words.outcome, words.isFallback, words.hasTimes], ["words", false, true]);
  assert.deepEqual([words.lasts(200_000), words.lasts(undefined), words.lasts(200_400)], [false, false, true]);
  const sheet = words.sheet();
  assert.deepEqual(sheet.lines().map(({ text, latin, isKorean }) => [text, latin, isKorean]).slice(0, 2), [["One", undefined, false], ["사랑해", "saranghae", true]]);
  assert.equal(sheet.isTimed, true);
  assert.deepEqual([0, 10_000, 15_000].map((at) => sheet.lit(at)), [undefined, 0, 1]);
  // Another recording's times are no good for this one, though its words are.
  words.lasts(300_000);
  assert.deepEqual([words.hasTimes, words.isOutdated], [true, true]);
  const other = words.sheet();
  assert.deepEqual([other.isTimed, other.lit(10_000), other.hasSameWords(sheet)], [false, undefined, true]);
});

test("each way a look can end has its name, with no words to show", async (t) => {
  const known = web(t);
  const outcome = async (answers: typeof known.answers) => {
    known.answers = answers;
    const none = shown(await coreInNode().look(songOf(), never()));
    assert.deepEqual([none.sheet().lines(), none.hasTimes], [[], false]);
    return none.outcome;
  };
  const nothing = { response: { sections: [], docs: [] }, result: { songs: [] }, results: [], data: [] };
  assert.equal(await outcome({ [LRCLIB]: [], "https://solr.sscdn.co/": () => new Response(`letras(${JSON.stringify(nothing)})`), "https://": nothing }), "none");
  assert.equal(await outcome({ [LRCLIB]: [sheetOf({ instrumental: true })] }), "instrumental");
  known.offline = true;
  assert.equal(await outcome({}), "unavailable");
});

test("a look that's dropped comes to nothing and gives up what it asked", async (t) => {
  const given: AbortSignal[] = [];
  web(t);
  t.mock.method(globalThis, "fetch", async (_url: string, { signal }: { signal: AbortSignal }) => {
    given.push(signal);
    return Promise.withResolvers<never>().promise;
  });
  const work = new Work();
  const look = coreInNode().look(songOf(), work.dropped);
  await settled();
  assert.ok(given.length > 0 && given.every(({ aborted }) => !aborted));
  work.end();
  assert.equal(await look, undefined);
  assert.ok(given.every(({ aborted }) => aborted));
});

test("what's found is kept, so the next panel asks no one", async (t) => {
  const known = web(t, { [LRCLIB]: [sheetOf({ duration: 200, syncedLyrics: "[00:10.00]One\n[00:15.00]Two" })] });
  const drawers = new Map<string, string>();
  const change = { read: (name: string) => drawers.get(name), write: (name: string, text: string) => void drawers.set(name, text) };
  const song = songOf({ lengthMs: 200_000 });
  assert.equal(shown(await coreInNode("", change).look(song, never())).outcome, "words");
  assert.ok(known.asked.length > 0);
  known.asked = [];
  known.offline = true;
  assert.equal(shown(await coreInNode("", change).look(song, never()), 200_000).sheet().isTimed, true);
});

test("lines are translated only out of another language", async (t) => {
  const known = web(t, { [GOOGLE]: [["Hello", "es"], ["World", "es"]] });
  const spanish = coreInNode("", { detectLanguage: async () => ({ isReliable: true, languages: [{ language: "es", percentage: 100 }] }) });
  const lines = ["Hola", "", "Mundo"];
  assert.deepEqual([await spanish.isTranslatable(lines, "en"), await spanish.isTranslatable(lines, "es")], [true, false]);
  assert.deepEqual(known.asked, []);
  const translation = await spanish.translate(lines, "en", never());
  assert.deepEqual([translation?.outcome, translation?.lines], ["lines", ["Hello", "", "World"]]);
  known.answers = {};
  const failed = await spanish.translate(["Adiós"], "en", never());
  assert.deepEqual([failed?.outcome, failed?.lines], ["failed", []]);
  const work = new Work();
  work.end();
  assert.equal(await spanish.translate(["Chau"], "en", work.dropped), undefined);
});

test("a link goes to the item itself, the same video, a search, or nowhere", async (t) => {
  const track = { title: "Song", artist: { name: "Band" }, album: { title: "Album" }, duration: 200, isrc: "QZ0000000001" };
  const known = web(t, {
    "https://api.deezer.com/track/1": { id: 1, ...track },
    "https://api.tidal.com/v1/tracks?isrc=QZ0000000001": { items: [{ id: 9, title: "Song", artists: [{ name: "Band" }], duration: 200, popularity: 1 }] },
  });
  const goes = async (url: string, service: string) => {
    const destination = await redirected(url, service);
    return destination === undefined ? undefined : [destination.how, destination.url];
  };
  const song = "https://www.deezer.com/track/1";
  assert.deepEqual(await goes(song, "tidal"), ["exact", "https://tidal.com/browse/track/9"]);
  assert.deepEqual(await goes(song, "amazonmusic"), ["search", "https://music.amazon.com/search/Song%20Band"]);
  assert.deepEqual(await goes("https://music.youtube.com/watch?v=dQw4w9WgXcQ", "youtube"), ["direct", "https://www.youtube.com/watch?v=dQw4w9WgXcQ"]);
  known.asked = [];
  assert.equal(await goes(song, "deezer"), undefined);
  // The extension may not ask it.
  assert.equal(await goes(song, "qobuz"), undefined);
  assert.deepEqual(known.asked, []);
});

test("a link is searched for when only MusicBrainz can't be asked, and left alone when the service can't", async (t) => {
  const down = () => Promise.reject(new TypeError("Failed to fetch"));
  const known = web(t, {
    "https://api.deezer.com/track/1": { id: 1, title: "Song", artist: { name: "Band" }, album: { title: "Album" }, duration: 200 },
    "https://labs.api.listenbrainz.org/": [{ spotify_track_ids: [] }],
    "https://musicbrainz.org/": down,
  });
  const destination = await redirected("https://www.deezer.com/track/1", "spotify");
  assert.deepEqual([destination?.how, destination?.url], ["search", "https://open.spotify.com/search/Song%20Band"]);
  assert.ok(known.asked.some(({ url }) => url.startsWith("https://musicbrainz.org/")));
  known.answers["https://labs.api.listenbrainz.org/"] = down;
  assert.equal(await redirected("https://www.deezer.com/track/1", "spotify"), undefined);
});
