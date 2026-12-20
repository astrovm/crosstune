import assert from "node:assert/strict";
import { test } from "node:test";
import { GOOGLE_URL } from "../src/translation.ts";

class ElementStub extends EventTarget {
  children: ElementStub[] = [];
  textContent = "";
  dataset: Record<string, string> = {};
  classes = new Set<string>();
  classList = {
    add: (name: string) => this.classes.add(name),
    remove: (name: string) => this.classes.delete(name),
    toggle: (name: string, on: boolean) => on ? this.classes.add(name) : this.classes.delete(name),
  };
  scrollIntoView() {}
  hidden = false;
  setAttribute() {}
  removeAttribute() {}
  toggleAttribute() {}
  querySelectorAll() { return []; }
  replaceChildren(...nodes: ElementStub[]) { this.children = nodes; }
  append(node: ElementStub) { this.children.push(node); }
}

test("the panel retries offline translations and restores repeated, skipped and unchanged lines", async (t) => {
  const words = new ElementStub();
  const problem = new ElementStub();
  const window = new EventTarget();
  const connection = { onLine: true };
  let sessionChanged = () => {};
  const current: { title: string; artist: string; lengthMs?: number } = { title: "Song", artist: "Band" };
  const english = "Dance with me tonight under the stars, my love";
  const lines = ["Baila conmigo", english, "Madrid", "Otra vez", "Baila conmigo"];
  const sent: string[][] = [];
  Object.assign(globalThis, {
    window,
    document: {
      documentElement: {}, querySelectorAll: () => [], querySelector: () => new ElementStub(),
      createElement: () => new ElementStub(),
      getElementById: (id: string) => id === "words" ? words : id === "translate-problem" ? problem : new ElementStub(),
    },
    chrome: {
      // This installation has the original permissions but no Amazon Music access.
      permissions: { contains: async ({ origins }: { origins: string[] }) => !origins.includes("https://music.amazon.com/*") },
      storage: {
        local: { get: async () => ({ translate: true }) },
        session: { get: async () => ({ "tab:1": { ...current } }) },
        onChanged: { addListener: (fn: (c: object, area: string) => void) => { sessionChanged = () => fn({}, "session"); } },
      },
      i18n: {
        getUILanguage: () => "en-US", getMessage: (key: string) => key,
        detectLanguage: async (text: string) => ({ isReliable: true, languages: [{ language: text === english ? "en" : "es", percentage: 100 }] }),
      },
    },
  });
  Object.defineProperty(globalThis, "navigator", { value: connection, configurable: true });
  t.mock.timers.enable({ apis: ["setInterval"] });
  t.mock.method(globalThis, "fetch", async (url: string, init: RequestInit) => {
    if (url.startsWith("https://lrclib.net/")) {
      return Response.json([{ trackName: "Song", artistName: "Band", duration: 295, syncedLyrics: lines.map((line, i) => `[00:0${i}.00]${line}`).join("\n") }]);
    }
    if (url.startsWith(GOOGLE_URL)) {
      sent.push(new URLSearchParams(String(init.body)).getAll("q"));
      if (sent.length > 1) return Response.json([["Dance with me", "es"], ["Madrid", "es"], ["Again", "es"]]);
    }
    connection.onLine = false;
    throw new Error("Offline");
  });

  await import("../src/panel.ts");
  await t.waitFor(() => assert.equal(problem.textContent, "lyricsOffline"));
  assert.deepEqual(words.children.map((line) => line.children.length), [0, 0, 0, 0, 0]);
  // A session update for this song must keep the pending translation.
  sessionChanged();
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(problem.textContent, "lyricsOffline");
  connection.onLine = true;
  window.dispatchEvent(new Event("online"));
  await t.waitFor(() => assert.equal(words.children[0]?.children.length, 1));
  const unique = ["Baila conmigo", "Madrid", "Otra vez"];
  assert.deepEqual(sent, [unique, unique]);
  assert.deepEqual(words.children.map((line) => line.children.map((layer) => layer.textContent)), [
    ["Dance with me"], [], [], ["Again"], ["Dance with me"],
  ]);
  connection.onLine = false;
  current.lengthMs = 295000;
  sessionChanged();
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.deepEqual(words.children.map((line) => line.textContent), lines);
});

test("the highlighted line belongs to the tab and recording whose clock the panel read", async (t) => {
  const words = new ElementStub();
  const session: Record<string, unknown> = {};
  let changed = () => {};
  const reads: number[] = [];
  let requests = 0;
  let reportDuration = true;
  let replyWithLyrics = () => {};
  const pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
  const position = { positionMs: 11000, durationMs: 295000, playing: true, videoId: "original" };
  let reply: (clock: typeof position) => void = () => {};
  const delayed = new Promise<typeof position>((resolve) => { reply = resolve; });
  Object.assign(globalThis, {
    window: new EventTarget(), matchMedia: () => ({ matches: true }),
    document: {
      visibilityState: "visible", documentElement: {}, querySelectorAll: () => [], querySelector: () => new ElementStub(),
      createElement: () => new ElementStub(),
      getElementById: (id: string) => id === "words" ? words : new ElementStub(),
    },
    chrome: {
      permissions: { contains: async () => true },
      tabs: {
        sendMessage: async (id: number, message: { type: string }) => {
          assert.equal(message.type, "crosstune-position");
          reads.push(id);
          if (reads.length === 5) return undefined;
          if (reads.length === 6) throw new Error("Tab closed");
          return reads.length === 2 ? delayed : position;
        },
      },
      storage: {
        local: { get: async () => ({}) },
        session: { get: async () => session },
        onChanged: { addListener: (fn: (c: object, area: string) => void) => { changed = () => fn({}, "session"); } },
      },
      i18n: { getUILanguage: () => "en", getMessage: (key: string) => key, detectLanguage: async () => ({ languages: [] }) },
    },
  });
  const network = { onLine: true };
  Object.defineProperty(globalThis, "navigator", { value: network, configurable: true });
  t.mock.timers.enable({ apis: ["setInterval"] });
  t.mock.method(globalThis, "fetch", async () => {
    requests++;
    await pending;
    return Response.json([{ trackName: "Song", artistName: "Band", duration: reportDuration ? position.durationMs / 1000 : undefined,
      syncedLyrics: `[00:10.50]Take ${requests}\n[00:15.50]Two\n[00:19.50]Three` }]);
  });
  const settle = () => new Promise<void>((resolve) => setImmediate(resolve));
  const tick = async () => { t.mock.timers.tick(300); await settle(); };
  await import(new URL("../src/panel.ts?playback", import.meta.url).href);
  await settle();
  await tick();
  assert.deepEqual(reads, []);
  const select = async (tabId: number, videoId: string, lengthMs = 295000) => {
    session["tab:1"] = { title: "Song", artist: "Band", tabId, videoId, lengthMs, playing: true, at: 1 };
    changed();
    await settle();
  };
  await select(1, "original");
  await select(1, "original", 295001);
  assert.equal(requests, 1, "rounding while a request is in flight must not restart it");
  replyWithLyrics();
  await settle();
  await tick();
  assert.equal(words.children[0]?.textContent, "Take 1");
  assert.equal(words.children[0]?.classes.has("now"), true);
  const played = () => JSON.parse(words.dataset["playback"] ?? "null");
  assert.deepEqual(played(), { ...position, tabId: 1, videoId: "original" });
  await select(8, "original");
  await tick();
  await select(1, "original");
  reply({ ...position, positionMs: 17000 });
  await settle();
  assert.equal(words.children[1]?.classes.has("now"), false);
  assert.deepEqual(played(), { ...position, tabId: 1, videoId: "original" });
  position.videoId = "new";
  await select(1, "new");
  await tick();
  assert.equal(words.children[0]?.textContent, "Take 2");
  assert.deepEqual(played(), { ...position, tabId: 1, videoId: "new" });
  position.durationMs = 340000;
  await select(1, "new", 340000);
  await tick();
  assert.equal(words.children[0]?.textContent, "Take 3");
  assert.deepEqual(played(), { ...position, tabId: 1, videoId: "new" });
  await select(1, "new", 340001);
  assert.equal(requests, 3);
  await tick();
  assert.equal(words.classes.has("following"), false);
  assert.equal(words.children[0]?.classes.has("now"), false);
  await tick();
  assert.equal(words.classes.has("following"), false);
  assert.deepEqual(reads, [1, 8, 1, 1, 1, 1]);
  await tick();
  assert.equal(words.classes.has("following"), true);
  // One live clock tick arrives before the next metadata poll.
  position.videoId = "third";
  position.positionMs = 16000;
  await tick();
  assert.equal(words.classes.has("following"), false, "the live video no longer matches");
  assert.equal(words.children[1]?.classes.has("now"), false);
  session["tab:1"] = { title: "Song", artist: "Band", tabId: 1, videoId: "third", playing: true, at: 1 };
  changed();
  await settle();
  await tick();
  assert.equal(words.children[1]?.classes.has("now"), true);
  network.onLine = false;
  await select(1, "third", 340000);
  await tick();
  assert.equal(words.children[1]?.classes.has("now"), true, "timed lyrics survive a late duration offline");
  assert.equal(requests, 4);
  network.onLine = true;
  position.durationMs = 295000;
  await select(1, "third", 295000);
  assert.equal(requests, 5, "a different recording must not reuse the early lyrics");
  assert.equal(words.children[0]?.textContent, "Take 5");

  // A response with no duration cannot confirm which recording supplied the words.
  reportDuration = false;
  session["tab:1"] = { title: "Song", artist: "Band", tabId: 1, videoId: "fourth", playing: true, at: 1 };
  changed();
  await settle();
  assert.equal(words.children[0]?.textContent, "Take 6");
  reportDuration = true;
  position.videoId = "fourth";
  position.durationMs = 293000;
  await select(1, "fourth", 295000);
  assert.equal(words.children[0]?.textContent, "Take 7");
  // A two-second correction can move outside the sheet's three-second tolerance.
  position.durationMs = 298000;
  await select(1, "fourth", 297000);
  assert.equal(words.children[0]?.textContent, "Take 8");
  await tick();
  assert.equal(words.children[1]?.classes.has("now"), true);
});
