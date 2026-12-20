import assert from "node:assert/strict";
import { test } from "node:test";
import { activeLine, fitsLength, follows, translates, viewOf, withKnownLength, type ViewInput } from "../src/panelview.ts";
import type { Lyrics } from "../src/lyrics.ts";

const words: Lyrics = { kind: "found", words: "One\nTwo", lines: [], source: "letras" };
const timed: Lyrics = { kind: "found", words: "One\nTwo", lines: [{ timeMs: 1_000, text: "One" }, { timeMs: 5_000, text: "Two" }], lengthMs: 200_000, source: "lrclib" };
const song = { title: "Song", artist: "Band", tabId: 1, at: 1, playing: true };
const base: ViewInput = { access: true, online: true, song, lyrics: words };

test("every state shows one thing, the most pressing", () => {
  assert.equal(viewOf({ ...base, access: false }), "access");
  assert.equal(viewOf({ ...base, song: null, lyrics: null }), "noSong");
  assert.equal(viewOf({ ...base, song: null, lyrics: null, online: false }), "noSong");
  assert.equal(viewOf(base), "words");
  assert.equal(viewOf({ ...base, lyrics: null }), "loading");
  assert.equal(viewOf({ ...base, lyrics: { kind: "none" } }), "none");
  assert.equal(viewOf({ ...base, lyrics: { kind: "instrumental" } }), "instrumental");
  assert.equal(viewOf({ ...base, lyrics: { kind: "unavailable" } }), "unavailable");
});

test("offline, words already found stay; anything else says it's offline", () => {
  assert.equal(viewOf({ ...base, online: false }), "words");
  assert.equal(viewOf({ ...base, online: false, lyrics: null }), "offline");
  assert.equal(viewOf({ ...base, online: false, lyrics: { kind: "unavailable" } }), "offline");
});

test("the line lit is the one being sung, a moment early", () => {
  const lines = [{ timeMs: 1_000, text: "One" }, { timeMs: 5_000, text: "Two" }, { timeMs: 9_000, text: "" }];
  assert.equal(activeLine(lines, 0), -1);
  assert.equal(activeLine(lines, 800), 0);
  assert.equal(activeLine(lines, 4_000), 0);
  assert.equal(activeLine(lines, 5_000), 1);
  assert.equal(activeLine(lines, 100_000), 2);
  assert.equal(activeLine([], 1_000), -1);
});

test("lines follow the music only when the site says where it is and they're for this recording", () => {
  assert.equal(follows(timed, { positionMs: 1, durationMs: 201_000, playing: true }), true);
  assert.equal(follows(timed, { positionMs: 1, durationMs: 300_000, playing: true }), false);
  assert.equal(follows(timed, { positionMs: 1, playing: true }), true);
  assert.equal(follows(timed, null), false);
  assert.equal(follows(words, { positionMs: 1, durationMs: 1, playing: true }), false);
  assert.equal(follows(null, { positionMs: 1, playing: true }), false);
});

test("lengths within three seconds are one recording, or there's no telling they aren't", () => {
  assert.equal(fitsLength(100_000, 103_000), true);
  assert.equal(fitsLength(100_000, 103_001), false);
  assert.equal(fitsLength(undefined, 103_001), true);
  assert.equal(fitsLength(100_000, undefined), true);
});

test("words are translated unless they're in the language they'd go into, once that's known", () => {
  assert.equal(translates(undefined, "es-AR"), false);
  assert.equal(translates("es", "es-AR"), false);
  assert.equal(translates("en", "es-AR"), true);
  // The browser wasn't sure: someone who turned translation on gets it.
  assert.equal(translates(null, "es-AR"), true);
  // Chinese by how it's written: simplified words are translated for someone reading traditional.
  assert.equal(translates("zh-CN", "zh-TW"), true);
  assert.equal(translates("zh-TW", "zh-TW"), false);
});

test("keep duration only across small corrections on the same tab and recording", () => {
  const old = { ...song, lengthMs: 295_000 };
  const paused = { ...song, playing: false, at: 10 };
  assert.equal(withKnownLength(null, old), old);
  assert.equal(withKnownLength(song, old), old);
  assert.equal(withKnownLength(old, null), null);
  assert.deepEqual(withKnownLength(old, paused), { ...paused, lengthMs: old.lengthMs });
  assert.deepEqual(withKnownLength(old, paused, { ...timed, lengthMs: 340_000 }), { ...paused, lengthMs: old.lengthMs });
  assert.deepEqual(withKnownLength(old, { ...old, lengthMs: 295_001 }), old);
  const adjusted = { ...old, lengthMs: 297_000 };
  assert.equal(withKnownLength(old, adjusted, { ...timed, lengthMs: 293_000 }), adjusted);
  assert.deepEqual(withKnownLength(old, adjusted, { ...timed, lengthMs: 295_000 }), old);
  assert.deepEqual(withKnownLength(old, adjusted, words), old);
  assert.deepEqual(withKnownLength(old, adjusted, { kind: "none" }), old);
  for (const changed of [{ tabId: 2 }, { title: "Other" }, { artist: "New" }, { videoId: "b" }, { lengthMs: 340_000 }]) {
    const next = { ...paused, ...changed };
    assert.equal(withKnownLength(old, next), next);
  }
});

test("a preview cannot follow a sheet with timestamps beyond the player duration", () => {
  const sheet: Lyrics = { kind: "found", words: "Start\nEnd", source: "lrclib",
    lines: [{ timeMs: 11000, text: "Start" }, { timeMs: 225000, text: "End" }] };
  const preview = { positionMs: 12000, playing: true, durationMs: 30000 };
  assert.equal(follows(sheet, preview), false);
  assert.equal(follows(sheet, { ...preview, durationMs: 224999 }), false);
  assert.equal(follows(sheet, { ...preview, durationMs: 225000 }), true);
  assert.equal(follows(sheet, { ...preview, durationMs: 295000 }), true);
  const gap = { ...sheet, lines: [...sheet.lines, { timeMs: 295001, text: "" }] };
  assert.equal(follows(gap, { ...preview, durationMs: 295000 }), true, "a trailing gap is not a sung line");
});
