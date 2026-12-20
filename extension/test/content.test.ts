import assert from "node:assert/strict";
import { test } from "node:test";
import { POSITION_MESSAGE } from "../src/song.ts";
import { progressBarSelector } from "../src/timeline.ts";

test("the Amazon transport slider is only used on Amazon Music", () => {
  assert.equal(progressBarSelector("music.amazon.com"), '#transport #progress-container[role="slider"]');
  assert.equal(progressBarSelector("www.deezer.com"), '.playbackTimeline__progressWrapper, input[data-testid="progress_bar"]');
});

test("a position reply identifies the current video between song reports", async (t) => {
  const location = { hostname: "music.youtube.com", search: "?v=original" };
  let loaded = true;
  let disconnected = false;
  let reports = 0;
  const media = { duration: 295, currentTime: 16, ended: false, paused: false };
  let ask = (_type?: string | null) => {};
  let response: unknown;
  const metadata = { title: "Song", artist: "Band", album: "Album" };
  const navigator: { mediaSession: { metadata: typeof metadata | null } } = { mediaSession: { metadata } };
  Object.defineProperty(globalThis, "navigator", { value: navigator, configurable: true });
  Object.assign(globalThis, {
    location,
    document: { querySelector: () => null, querySelectorAll: () => loaded ? [media] : [] },
    MutationObserver: class {
      observe(target: Document, options: MutationObserverInit) {
        assert.equal(target, document);
        assert.deepEqual(options, { attributes: true, attributeFilter: ["aria-valuenow"], subtree: true });
      }
      disconnect() { disconnected = true; }
    },
    chrome: { runtime: { sendMessage: async () => { reports++; }, onMessage: { addListener: (fn: (message: object | undefined, sender: object, reply: (value: unknown) => void) => void) => {
      ask = (type = POSITION_MESSAGE) => fn(type === null ? undefined : { type }, {}, (value) => { response = value; });
    } } } },
  });
  t.mock.timers.enable({ apis: ["setInterval"] });
  await import("../src/content.ts");
  ask(null);
  ask("unrelated");
  assert.equal(response, undefined);
  const position = { title: "Song", artist: "Band", positionMs: 16000, durationMs: 295000, playing: true };
  ask();
  assert.deepEqual(response, { ...position, videoId: "original" });
  location.search = "?v=another";
  ask();
  assert.deepEqual(response, { ...position, videoId: "another" });
  metadata.title = "Another song";
  metadata.artist = "Another band";
  ask();
  assert.deepEqual(response, { ...position, title: metadata.title, artist: metadata.artist, videoId: "another" });
  navigator.mediaSession.metadata = null;
  ask();
  assert.equal(response, null);
  navigator.mediaSession.metadata = metadata;
  loaded = false;
  ask();
  assert.equal(response, null);
  loaded = true;
  ask("crosstune-stop-amazon");
  ask();
  assert.equal(disconnected, false);
  assert.ok(response);
  location.hostname = "music.amazon.com";
  ask();
  assert.ok(response);
  assert.equal(disconnected, false);
  ask("crosstune-stop-amazon");
  assert.equal(disconnected, true);
  response = undefined;
  ask();
  assert.equal(response, undefined);
  t.mock.timers.tick(3000);
  assert.equal(reports, 0);
});
