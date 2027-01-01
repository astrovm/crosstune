import assert from "node:assert/strict";
import { test } from "node:test";
import { currentSong, songsIn, tabKey, videoIdOf, type TabSong } from "../src/song.ts";

const song = (title: string, tabId: number, at: number, playing: boolean): TabSong => ({ host: "open.spotify.com", title, artist: "Band", album: "", tabId, at, playing });

test("the current song is the one playing, whichever tab said so last", () => {
  assert.equal(currentSong([song("Paused later", 1, 200, false), song("Playing", 2, 100, true)])?.title, "Playing");
  assert.equal(currentSong([song("Older", 1, 100, true), song("Newer", 2, 200, true)])?.title, "Newer");
});

test("with nothing playing, the last one heard stays", () => {
  assert.equal(currentSong([song("Older", 1, 100, false), song("Newer", 2, 200, false)])?.title, "Newer");
  assert.equal(currentSong([]), null);
});

test("only YouTube's own addresses say which video it is", () => {
  assert.equal(videoIdOf("music.youtube.com", "?v=abc&list=x"), "abc");
  assert.equal(videoIdOf("www.youtube.com", "?v=abc"), "abc");
  assert.equal(videoIdOf("www.youtube.com", "?list=x"), undefined);
  assert.equal(videoIdOf("notyoutube.com", "?v=abc"), undefined);
  assert.equal(videoIdOf("open.spotify.com", "?v=abc"), undefined);
});

test("the songs are read from their tabs' keys, whatever else the session keeps", () => {
  const playing = song("Song", 7, 1, true);
  assert.deepEqual(songsIn({ [tabKey(7)]: playing, "core:lyrics.json": "[]" }), [playing]);
});
