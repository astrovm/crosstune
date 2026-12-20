import assert from "node:assert/strict";
import { test } from "node:test";
import { fixture } from "./support.ts";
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
  scrolls = 0;
  scrollIntoView() { this.scrolls++; }
  hidden = false;
  setAttribute() {}
  removeAttribute() {}
  toggleAttribute() {}
  querySelectorAll() { return []; }
  replaceChildren(...nodes: ElementStub[]) { this.children = nodes; }
  append(node: ElementStub) { this.children.push(node); }
}

test("the open panel tracks the player, including late recording details and offline changes", async (t) => {
  const words = new ElementStub();
  const redraw = t.mock.method(words, "replaceChildren");
  const state = new ElementStub();
  const stateWrites = t.mock.method(state, "setAttribute");
  const problem = new ElementStub();
  const message = new ElementStub();
  const window = new EventTarget();
  let translated = false;
  let turnOnTranslation = () => {};
  const session: Record<string, unknown> = {};
  let changed = () => {};
  let granted = true;
  let permissionsChanged = () => {};
  const reads: number[] = [];
  let requests = 0;
  const signals: RequestInit["signal"][] = [];
  let sessionReads = 0;
  let reportDuration = true;
  let instrumental = false;
  let unavailable = false;
  let replyWithLyrics = () => {};
  let pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
  const position = { title: "Song", artist: "Band", positionMs: 11000, durationMs: 295000, playing: true, videoId: "original" };
  let reply: (clock: typeof position) => void = () => {};
  const delayed = new Promise<typeof position>((resolve) => { reply = resolve; });
  Object.assign(globalThis, {
    window, matchMedia: () => ({ matches: true }),
    document: {
      visibilityState: "visible", documentElement: {}, querySelectorAll: () => [], querySelector: () => new ElementStub(),
      createElement: () => new ElementStub(),
      getElementById: (id: string) => {
        if (id === "words") return words;
        if (id === "state") return state;
        if (id === "message") return message;
        if (id === "translate-problem") return problem;
        return new ElementStub();
      },
    },
    chrome: {
      permissions: {
        contains: async ({ origins }: { origins: string[] }) => granted && !origins.includes("https://music.amazon.com/*"),
        onRemoved: { addListener: (cb: () => void) => { permissionsChanged = cb; } },
      },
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
        session: { get: async () => { sessionReads++; return session; } },
        onChanged: { addListener: (fn: (c: object, area: string) => void) => {
          changed = () => fn({}, "session");
          turnOnTranslation = () => fn({ translate: { newValue: true } }, "local");
        } },
      },
      i18n: {
        getUILanguage: () => "en-US", getMessage: (key: string) => key,
        detectLanguage: async (text: string) => ({ isReliable: true, languages: [{ language: text === english ? "en" : "es", percentage: 100 }] }),
      },
    },
  });
  const english = "Dance with me tonight under the stars, my love";
  const lines = ["Baila conmigo", english, "Madrid", "Otra vez", "Baila conmigo"];
  const sent: string[][] = [];
  const network = { onLine: true };
  Object.defineProperty(globalThis, "navigator", { value: network, configurable: true });
  t.mock.timers.enable({ apis: ["setInterval", "setTimeout"] });
  t.mock.method(globalThis, "fetch", async (url: string, init: RequestInit) => {
    if (translated) {
      if (url.startsWith("https://lrclib.net/")) {
        return Response.json([{ trackName: "Song", artistName: "Band", duration: 295, syncedLyrics: lines.map((line, i) => `[00:0${i}.00]${line}`).join("\n") }]);
      }
      if (url.startsWith(GOOGLE_URL)) {
        sent.push(new URLSearchParams(String(init.body)).getAll("q"));
        if (sent.length > 1) return Response.json([["Dance with me", "es"], ["Madrid", "es"], ["Again", "es"]]);
      }
      network.onLine = false;
      throw new Error("Offline");
    }
    requests++;
    signals.push(init.signal);
    const firstSite = position.videoId === "plain-before-disconnect" || (position.videoId === "plain-duration-first" && !unavailable);
    if (firstSite && url.startsWith("https://lrclib.net/")) {
      return Response.json([{ trackName: "Song", artistName: "Band", plainLyrics: "Still here" }]);
    }
    await pending;
    if (instrumental) {
      return Response.json(url.startsWith("https://lrclib.net/") ?
        [{ trackName: "Song", artistName: "Band", instrumental: true }] : {});
    }
    if (unavailable) return new Response(null, { status: 503 });
    if (position.videoId === "FTQbiNvZqaY" || position.videoId.startsWith("ytm-")) {
      if (url.startsWith("https://music.youtube.com/youtubei/v1/next")) {
        return new Response(fixture("ytm-next-lyrics.json").replace("MUSIC_VIDEO_TYPE_ATV", "MUSIC_VIDEO_TYPE_OMV"));
      }
      if (url.startsWith("https://music.youtube.com/youtubei/v1/browse")) {
        return Response.json({ timedLyricsData: [
          { lyricLine: "Full", cueRange: { startTimeMilliseconds: "10000" } },
          { lyricLine: "End", cueRange: { startTimeMilliseconds: "260000" } },
        ] });
      }
      return Response.json([]);
    }
    if (position.videoId.startsWith("corrected-last-line")) {
      const words = reportDuration
        ? { duration: position.videoId.endsWith("unknown") ? undefined : 295, syncedLyrics: "[00:10.00]Long\n[04:54.90]End" }
        : { plainLyrics: "Plain" };
      return Response.json(url.startsWith("https://lrclib.net/") ? [{ trackName: "Song", artistName: "Band", ...words }] : {});
    }
    if (position.videoId.startsWith("preview-different-timing")) {
      const end = position.videoId.includes("short sheet") ? "00:25.00" : "04:20.00";
      return Response.json(url.startsWith("https://lrclib.net/") ? [
        { trackName: "Song", artistName: "Band", duration: position.videoId.endsWith("declared") ? 340 : undefined,
          syncedLyrics: position.videoId.endsWith("edited") && position.durationMs > 30000
            ? "[00:10.00]Edited\n[04:20.00]End" : `[00:10.00]Preview\n[${end}]End` },
        { trackName: "Song", artistName: "Band", duration: 295, syncedLyrics: "[00:14.00]Recording\n[04:21.00]End" },
      ] : {});
    }
    if (position.videoId.startsWith("preview-unknown-length")) {
      return Response.json([{ trackName: "Song", artistName: "Band", syncedLyrics: "[00:10.00]Full\n[04:20.00]End" }]);
    }
    if (position.videoId.startsWith("shortened")) {
      const end = position.videoId === "shortened-at-end" ? "54.90" : "54.00";
      return Response.json([
        { trackName: "Song", artistName: "Band", duration: 295, syncedLyrics: `[00:10.00]Long\n[04:${end}]End` },
        { trackName: "Song", artistName: "Band", duration: 293, syncedLyrics: "[00:10.00]Short\n[04:50.00]End" },
      ]);
    }
    if (position.videoId.startsWith("nearby")) {
      return Response.json([
        { trackName: "Song", artistName: "Band", duration: 292, syncedLyrics: "[00:13.00]Sheet 292\n[00:19.00]End" },
        { trackName: "Song", artistName: "Band", duration: 295, syncedLyrics: "[00:10.00]Sheet 295\n[00:19.00]End" },
      ]);
    }
    if (position.videoId === "refresh-for-preview" && reportDuration) {
      return Response.json([{ trackName: "Song", artistName: "Band", duration: 15,
        syncedLyrics: "[00:02.00]Preview\n[00:14.00]End" }]);
    }
    const plain = position.videoId.startsWith("plain-late-recording") ? position.durationMs === 295000 : position.videoId.startsWith("plain");
    if (plain || (position.videoId.startsWith("refresh-to-plain") && reportDuration)) {
      return Response.json(url.startsWith("https://lrclib.net/") ?
        [{ trackName: "Song", artistName: "Band", plainLyrics: "Still here" }] : {});
    }
    // On the fourth video the initial answer can be superseded by a
    // recording with a known duration once the player reports its length.
    if (!reportDuration && position.videoId === "fourth") return Response.json([
      { trackName: "Song", artistName: "Band", syncedLyrics: `[00:10.50]Take ${requests}\n[00:15.50]Two` },
      { trackName: "Song", artistName: "Band", duration: 293, syncedLyrics: "[00:10.50]Other take" },
    ]);
    if (position.videoId === "two-durations") {
      return Response.json([292, 295].map((duration) => ({ trackName: "Song", artistName: "Band", duration,
        syncedLyrics: `[00:10.50]Sheet ${duration}\n[00:15.50]Two\n[00:19.50]Three` })));
    }
    if (position.videoId.startsWith("identical")) {
      return Response.json([{ trackName: "Song", artistName: "Band", duration: position.durationMs / 1000,
        syncedLyrics: "[00:10.50]One\n[00:15.50]Two\n[00:19.50]Three" }]);
    }
    if (position.videoId === "corrected") {
      return Response.json([293, 298].map((duration) => ({ trackName: "Song", artistName: "Band", duration,
        syncedLyrics: `[00:10.50]Recording ${duration}\n[00:15.50]Two\n[00:19.50]Three` })));
    }
    return Response.json([{ trackName: "Song", artistName: "Band", duration: reportDuration ? position.durationMs / 1000 : undefined,
      syncedLyrics: `[00:10.50]Take ${requests}\n[00:15.50]Two\n[00:19.50]Three` }]);
  });
  const settle = () => new Promise<void>((resolve) => setImmediate(resolve));
  const tick = async () => { t.mock.timers.tick(300); await settle(); };
  const finishRetries = async () => {
    for (let retry = 0; retry < 2; retry++) {
      t.mock.timers.tick(1000);
      await settle();
    }
  };
  await import("../src/panel.ts");
  await settle();
  await tick();
  assert.deepEqual(reads, []);
  window.dispatchEvent(new Event("online"));
  await settle();
  assert.equal(requests, 0);
  assert.equal(redraw.mock.callCount(), 0, "an empty panel needs no lyric redraw");
  const select = async (tabId: number, videoId: string, lengthMs = 295000) => {
    session["tab:1"] = { title: "Song", artist: "Band", tabId, videoId, lengthMs, playing: true, at: 1 };
    changed();
    await settle();
  };

  const clearPlayer = async () => {
    delete session["tab:1"];
    changed();
    await settle();
  };

  await t.test("a highlighted line belongs to the tab and recording whose clock the panel read", async () => {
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
    await select(1, "original");
    assert.ok(played(), "an unchanged session keeps its highlight between position checks");
    await select(8, "original");
    assert.equal(played(), null, "the other tab has not sent a clock yet");
    assert.equal(words.children[0]?.classes.has("now"), false);
    await tick();
    await select(1, "original");
    reply({ ...position, positionMs: 17000 });
    await settle();
    assert.equal(words.children[1]?.classes.has("now"), false);
    assert.equal(played(), null, "a late reply cannot restore the other tab's clock");
    position.videoId = "new";
    const before = sessionReads;
    await select(1, "new");
    assert.equal(sessionReads, before + 1, "a stable lookup needs no second session read");
    assert.equal(played(), null, "the old highlight must be cleared on a new recording");
    assert.deepEqual(JSON.parse(words.dataset["recording"] ?? "null"), session["tab:1"]);
    await tick();
    assert.equal(words.children[0]?.textContent, "Take 2");
    assert.deepEqual(played(), { ...position, tabId: 1, videoId: "new" });
    position.durationMs = 340000;
    await select(1, "new", 340000);
    await tick();
    assert.equal(words.children[0]?.textContent, "Take 3");
    assert.deepEqual(played(), { ...position, tabId: 1, videoId: "new" });
    // Switching between two cached sheets skips the loading state. Neither
    // the words nor the highlight from the previous recording may carry over.
    await select(1, "new", 295000);
    assert.equal(words.children[0]?.textContent, "Take 2");
    assert.equal(played(), null);
    assert.equal(words.classes.has("following"), false);
    await select(1, "new", 340001);
    assert.equal(words.children[0]?.textContent, "Take 3");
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

    // The first timed copy has no duration, and the second is a 293-second recording.
    position.videoId = "fourth";
    reportDuration = false;
    session["tab:1"] = { title: "Song", artist: "Band", tabId: 1, videoId: "fourth", playing: true, at: 1 };
    changed();
    await settle();
    assert.equal(words.children[0]?.textContent, "Take 6");
    const unknown = session["tab:1"];
    network.onLine = false;
    await clearPlayer();
    session["tab:1"] = unknown;
    changed();
    await settle();
    assert.equal(words.children[0]?.textContent, "Take 6", "an exact replay keeps even a sheet with no duration");
    network.onLine = true;
    reportDuration = true;
    position.durationMs = 293000;
    await select(1, "fourth", 295000);
    assert.equal(words.children[0]?.textContent, "Take 7");
    await tick();
    assert.equal(words.classes.has("following"), true);
    position.durationMs = 297000;
    await tick();
    assert.equal(words.classes.has("following"), false, "a clock within two seconds of the player can be four seconds from the sheet");
    // A two-second correction can move outside the sheet's three-second tolerance.
    position.durationMs = 298000;
    await select(1, "fourth", 297000);
    assert.equal(words.children[0]?.textContent, "Take 8");
    await tick();
    assert.equal(words.children[1]?.classes.has("now"), true);
  });

  await t.test("a duration correction during a lookup selects the sheet for the updated length", async () => {
    position.videoId = "corrected";
    position.positionMs = 11000;
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await select(1, position.videoId, 295000);
    position.durationMs = 297000;
    await select(1, position.videoId, 297000);
    replyWithLyrics();
    await settle();
    await tick();
    assert.equal(words.children[0]?.textContent, "Recording 298");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a rounded length keeps the cached sheet offline, even after clearing the session", async () => {
    const before = requests;
    network.onLine = false;
    await clearPlayer();
    assert.equal(words.children.length, 0);
    position.videoId = "original";
    position.durationMs = 295001;
    await select(1, "original", 295001);
    await tick();
    assert.equal(words.children[0]?.textContent, "Take 1");
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(requests, before);
    // A saved length cannot identify another tab that has no duration yet.
    session["tab:1"] = { title: "Song", artist: "Band", tabId: 2, videoId: "original", playing: true, at: 1 };
    changed();
    await settle();
    assert.equal(words.children.length, 0);
    network.onLine = true;
  });

  await t.test("equal-length tracks cannot borrow another song's clock between metadata polls", async () => {
    position.title = "Song";
    position.artist = "Band";
    await select(1, "original");
    await tick();
    assert.equal(words.classes.has("following"), true);
    for (const key of ["title", "artist"] as const) {
      const before = position[key];
      position[key] = "Other";
      await tick();
      assert.equal(words.classes.has("following"), false, key);
      assert.equal(words.children.some((line) => line.classes.has("now")), false, "the previous line must lose its highlight");
      assert.equal(words.dataset["playback"], undefined);
      position[key] = before;
      await tick();
      assert.equal(words.classes.has("following"), true);
    }
  });

  await t.test("the panel drops playback data while another song has no lyrics", async () => {
    await select(1, "original");
    await tick();
    assert.ok(words.dataset["playback"]);
    network.onLine = false;
    session["tab:1"] = { title: "New song", artist: "Band", tabId: 1, playing: true, at: 1 };
    changed();
    await settle();
    assert.equal(words.children.length, 0);
    assert.equal(words.dataset["playback"], undefined);
    network.onLine = true;
  });

  await t.test("two matching player durations suffice for a timed sheet without a duration", async () => {
    reportDuration = false;
    position.videoId = "untimed-duration";
    position.durationMs = 295000;
    await select(1, position.videoId, position.durationMs);
    const before = requests;
    assert.equal(words.children[0]?.textContent, "Take " + before);
    position.durationMs = 297000;
    await tick();
    assert.equal(words.classes.has("following"), true);
    position.durationMs = 299000;
    await tick();
    assert.equal(words.classes.has("following"), false, "rounding cannot move the reference duration at each poll");
    network.onLine = false;
    await clearPlayer();
    position.durationMs = 295001;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Take " + before);
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(requests, before);
    await clearPlayer();
    network.onLine = true;
    await select(1, position.videoId, 295002);
    assert.equal(requests, before, "rounding a known player length also works online");
    position.durationMs = 30000;
    await tick();
    assert.equal(words.classes.has("following"), false, "a preview must not move the full song's highlight");
    network.onLine = true;
    reportDuration = true;
  });

  await t.test("a cached instrumental result cannot hide a different recording's lyrics", async () => {
    network.onLine = true;
    position.videoId = "instrumental";
    position.durationMs = 295000;
    instrumental = true;
    await select(1, position.videoId, position.durationMs);
    assert.equal(words.children.length, 0);
    await clearPlayer();
    const attempts = requests;
    await select(1, position.videoId, position.durationMs);
    assert.equal(requests, attempts, "an exact instrumental replay does not ask again");
    assert.equal(words.children.length, 0);
    await clearPlayer();
    network.onLine = false;
    await select(1, position.videoId, 295001);
    assert.equal(message.textContent, "lyricsOffline");
    await clearPlayer();
    network.onLine = true;
    instrumental = false;
    await select(1, position.videoId, 295001);
    assert.equal(words.children[0]?.textContent, "Take " + requests);
  });

  const selectWithoutDuration = async (videoId: string, tabId = 1) => {
    session["tab:1"] = { title: "Song", artist: "Band", tabId, videoId, at: 1, playing: true };
    changed();
    await settle();
  };

  await t.test("a live clock confirms the length before the stored player reports it offline", async () => {
    position.videoId = "live";
    position.durationMs = 295000;
    position.positionMs = 11000;
    reportDuration = false;
    await selectWithoutDuration(position.videoId);
    await tick();
    const line = words.children[0]?.textContent;
    assert.equal(words.children[0]?.classes.has("now"), true);
    position.durationMs = 30000;
    await tick();
    assert.equal(words.classes.has("following"), false, "the live clock already established the full duration");
    position.durationMs = 295000;
    network.onLine = false;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, line);
    assert.equal(words.children[0]?.classes.has("now"), true);
    await clearPlayer();
    await select(1, position.videoId, 295001);
    assert.equal(words.children[0]?.textContent, line);
    await select(1, "untimed-duration", 295000);
    assert.ok(words.children[0]?.textContent, "learning one duration must preserve other offline recordings");
  });

  await t.test("revoking site access clears the highlight until access returns", async () => {
    position.videoId = "live";
    await select(1, position.videoId);
    await tick();
    assert.ok(words.dataset["playback"]);
    granted = false;
    permissionsChanged();
    await settle();
    assert.equal(words.dataset["playback"], undefined);
    await tick();
    assert.equal(words.dataset["playback"], undefined);
    assert.equal(words.classes.has("following"), false);
    granted = true;
    permissionsChanged();
    await settle();
    await tick();
    assert.ok(words.dataset["playback"]);
  });

  await t.test("identical words cannot transfer the current line to a different recording", async () => {
    network.onLine = true;
    reportDuration = true;
    position.videoId = "identical-original";
    await select(1, position.videoId);
    position.videoId = "identical-remaster";
    await select(1, position.videoId);
    position.positionMs = 16000;
    await tick();
    assert.equal(words.children[1]?.classes.has("now"), true);
    position.videoId = "identical-original";
    position.positionMs = 0;
    await select(1, position.videoId);
    assert.equal(words.children[1]?.classes.has("now"), false);
    assert.equal(words.dataset["playback"], undefined);
  });

  await t.test("a matching timed sheet takes priority over an older instrumental result", async () => {
    network.onLine = true;
    position.videoId = "recovered";
    position.positionMs = 11000;
    position.durationMs = 295000;
    instrumental = true;
    await select(1, position.videoId);
    assert.equal(words.children.length, 0);
    await clearPlayer();
    instrumental = false;
    await selectWithoutDuration(position.videoId);
    const line = words.children[0]?.textContent;
    assert.ok(line);
    network.onLine = false;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, line);
    assert.equal(words.children[0]?.classes.has("now"), true);
    network.onLine = true;
  });

  await t.test("the exact sheet still wins when a later lookup also returned compatible lyrics", async () => {
    position.videoId = "two-sheets";
    await select(1, position.videoId);
    const exact = words.children[0]?.textContent;
    assert.ok(exact);
    await clearPlayer();
    await selectWithoutDuration(position.videoId);
    assert.notEqual(words.children[0]?.textContent, exact);
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, exact);
  });

  await t.test("plain lyrics survive a late duration offline", async () => {
    network.onLine = true;
    position.videoId = "plain";
    await selectWithoutDuration(position.videoId);
    await t.waitFor(() => assert.equal(words.children[0]?.textContent, "Still here"));
    network.onLine = false;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Still here");
  });

  await t.test("offline timing survives when storage reports the duration before the first clock", async () => {
    network.onLine = true;
    position.videoId = "stored-first";
    position.durationMs = 295000;
    reportDuration = false;
    await selectWithoutDuration(position.videoId);
    const before = words.children[0]?.textContent;
    assert.ok(before);
    network.onLine = false;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, before);
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a clock chooses an exact cached sheet without relabelling an approximate one", async () => {
    network.onLine = true;
    position.videoId = "two-durations";
    position.durationMs = 295000;
    reportDuration = true;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    await clearPlayer();
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children[0]?.textContent, "Sheet 292");
    position.durationMs = 30000;
    await tick();
    assert.equal(words.classes.has("following"), false);
    position.durationMs = 295000;
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    assert.equal(words.children[0]?.classes.has("now"), true);
    await select(1, position.videoId);
    await clearPlayer();
    network.onLine = false;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    await clearPlayer();
    await select(1, position.videoId, 292000);
    assert.equal(words.children[0]?.textContent, "Sheet 292");
  });

  await t.test("a previous lookup with the right key but wrong timing cannot displace a matching sheet", async () => {
    for (const duration of [340000, 292000]) {
      network.onLine = true;
      reportDuration = true;
      position.videoId = "wrong-time-" + duration;
      position.durationMs = duration;
      await select(1, position.videoId);
      await t.waitFor(() => assert.ok(words.children[0]?.textContent));
      const wrong = words.children[0]?.textContent;
      await clearPlayer();
      position.durationMs = 295000;
      await selectWithoutDuration(position.videoId);
      const correct = words.children[0]?.textContent;
      assert.ok(correct);
      assert.notEqual(correct, wrong);
      await select(1, position.videoId);
      assert.equal(words.children[0]?.textContent, correct);
      await tick();
      assert.equal(words.children[0]?.classes.has("now"), true);
      network.onLine = false;
      await clearPlayer();
      await select(1, position.videoId);
      assert.equal(words.children[0]?.textContent, correct);
    }
  });

  await t.test("an old instrumental result cannot displace newly visible words without a sheet duration offline", async () => {
    for (const liveFirst of [false, true]) {
      network.onLine = true;
      position.videoId = "untimed-recovery-" + liveFirst;
      position.durationMs = 295000;
      instrumental = true;
      await select(1, position.videoId);
      assert.equal(words.children.length, 0);
      await clearPlayer();
      instrumental = false;
      reportDuration = false;
      await selectWithoutDuration(position.videoId);
      const line = words.children[0]?.textContent;
      assert.ok(line);
      network.onLine = false;
      if (liveFirst) await tick();
      await select(1, position.videoId);
      await tick();
      assert.equal(words.children[0]?.textContent, line);
      assert.equal(words.children[0]?.classes.has("now"), true);
    }
    reportDuration = true;
  });

  await t.test("a rounded clock prefers the nearest sheet even when a provisional sheet is newer", async () => {
    network.onLine = true;
    position.videoId = "nearby";
    position.durationMs = 295000;
    position.positionMs = 11000;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    await clearPlayer();
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children[0]?.textContent, "Sheet 292");
    position.durationMs = 294999;
    await select(1, position.videoId, 294999);
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    assert.equal(words.children[0]?.classes.has("now"), true);
    await clearPlayer();
    await select(1, position.videoId, 292001);
    assert.equal(words.children[0]?.textContent, "Sheet 292");
    await clearPlayer();
    await select(1, position.videoId, 293500);
    assert.equal(words.children[0]?.textContent, "Sheet 292", "the newest of two equally close answers wins when neither query was exact");
  });

  for (const first of ["clock", "storage"]) {
    await t.test("proven timing wins when a rounded duration arrives from " + first, async () => {
      network.onLine = true;
      position.videoId = "rounded-labelled-" + first;
      position.durationMs = 295000;
      reportDuration = true;
      await select(1, position.videoId);
      const known = words.children[0]?.textContent;
      assert.ok(known);
      await clearPlayer();
      reportDuration = false;
      await selectWithoutDuration(position.videoId);
      assert.notEqual(words.children[0]?.textContent, known);
      const before = requests;
      position.durationMs = 294999;
      if (first === "clock") await tick();
      await select(1, position.videoId, position.durationMs);
      await tick();
      reportDuration = true;
      assert.equal(words.children[0]?.textContent, known);
      assert.equal(requests, before);
    });
  }

  await t.test("a shorter duration can put the final sung line outside the recording", async () => {
    network.onLine = true;
    position.videoId = "shortened";
    position.durationMs = 295000;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Long");
    position.durationMs = 293000;
    await select(1, position.videoId, 293000);
    await tick();
    assert.equal(words.children[0]?.textContent, "Short");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a reconnect does not replace visible plain words with a failed lookup", async () => {
    network.onLine = true;
    position.videoId = "plain-reconnect";
    await selectWithoutDuration(position.videoId);
    await t.waitFor(() => assert.equal(words.children[0]?.textContent, "Still here"));
    network.onLine = false;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Still here");
    const writes = stateWrites.mock.callCount();
    const before = requests;
    network.onLine = true;
    unavailable = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    unavailable = false;
    assert.equal(words.children[0]?.textContent, "Still here");
    assert.equal(requests, before);
    assert.equal(stateWrites.mock.callCount(), writes, "reconnecting must not redraw the state for plain words");
  });

  await t.test("the panel still looks up a missing song on reconnect", async () => {
    network.onLine = false;
    position.videoId = "reconnected";
    position.durationMs = 295000;
    await select(1, position.videoId);
    assert.equal(message.textContent, "lyricsOffline");
    network.onLine = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    assert.equal(words.children[0]?.textContent, "Take " + requests);
  });

  await t.test("a preview lookup can supply its full-length sheet offline", async () => {
    network.onLine = true;
    reportDuration = true;
    position.videoId = "preview-to-song";
    position.durationMs = 295000;
    position.positionMs = 11000;
    await select(1, position.videoId, 30000);
    await t.waitFor(() => assert.ok(words.children[0]?.textContent));
    const line = words.children[0]?.textContent;
    network.onLine = false;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, line);
    assert.equal(words.children[0]?.classes.has("now"), true);
    // The sheet declared its full length. The preview can still read it
    // after rounding, but must never use that timing.
    await clearPlayer();
    position.durationMs = 30001;
    await select(2, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, line);
    assert.equal(words.classes.has("following"), false);
    position.durationMs = 295000;
  });

  await t.test("reconnecting before a late duration also retains plain words", async () => {
    network.onLine = true;
    position.videoId = "plain-online-first";
    await selectWithoutDuration(position.videoId);
    await t.waitFor(() => assert.equal(words.children[0]?.textContent, "Still here"));
    network.onLine = false;
    window.dispatchEvent(new Event("offline"));
    const before = requests;
    network.onLine = true;
    unavailable = true;
    window.dispatchEvent(new Event("online"));
    await select(1, position.videoId);
    unavailable = false;
    assert.equal(words.children[0]?.textContent, "Still here");
    assert.equal(requests, before);
  });

  await t.test("a small correction can move closer to a different cached sheet", async () => {
    network.onLine = true;
    position.videoId = "nearby";
    position.durationMs = 292000;
    await clearPlayer();
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId, 292000);
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 292");
    position.durationMs = 294999;
    await select(1, position.videoId, position.durationMs);
    assert.equal(words.children[0]?.textContent, "Sheet 295", "storage can correct timing before the next poll");
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("on reconnect replace invalid offline timing with a fitting sheet", async () => {
    network.onLine = true;
    position.videoId = "shortened-reconnect";
    position.durationMs = 295000;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Long");
    network.onLine = false;
    position.durationMs = 293000;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Long");
    assert.equal(words.classes.has("following"), false);
    network.onLine = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    await tick();
    assert.equal(words.children[0]?.textContent, "Short");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a failed timing refresh keeps the readable sheet and can retry", async () => {
    network.onLine = true;
    position.videoId = "shortened-retry";
    position.durationMs = 295000;
    await select(1, position.videoId);
    network.onLine = false;
    position.durationMs = 293000;
    await select(1, position.videoId, position.durationMs);
    assert.equal(words.children[0]?.textContent, "Long");
    network.onLine = true;
    instrumental = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    instrumental = false;
    assert.equal(words.children[0]?.textContent, "Long");
    window.dispatchEvent(new Event("online"));
    await settle();
    await tick();
    assert.equal(words.children[0]?.textContent, "Short");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a corrected live clock selects the closest timing before storage catches up", async () => {
    network.onLine = true;
    position.videoId = "nearby";
    position.positionMs = 14500;
    position.durationMs = 292000;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 292");
    assert.equal(words.children[0]?.classes.has("now"), true);
    position.durationMs = 294999;
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    assert.equal(words.children[0]?.classes.has("now"), true);
    const scrolls = words.children[0]?.scrolls;
    const writes = stateWrites.mock.callCount();
    await tick();
    assert.equal(words.children[0]?.scrolls, scrolls, "a repeated clock leaves the current line in place");
    assert.equal(stateWrites.mock.callCount(), writes, "a repeated clock leaves the panel state alone");
    position.durationMs = 292000;
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 292");
    assert.equal(words.children[0]?.classes.has("now"), true);
    position.positionMs = 11000;
  });

  await t.test("an exact query with invalid timing can recover when the network returns", async () => {
    network.onLine = true;
    position.videoId = "invalid-exact";
    position.durationMs = 340000;
    reportDuration = true;
    await select(1, position.videoId, 295000);
    await t.waitFor(() => assert.ok(words.children[0]?.textContent));
    const original = words.children[0]?.textContent;
    network.onLine = false;
    position.durationMs = 295000;
    await tick();
    assert.equal(words.classes.has("following"), false);
    network.onLine = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    await tick();
    assert.notEqual(words.children[0]?.textContent, original);
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a timed sheet without a duration stays with the player that supplied it", async () => {
    network.onLine = true;
    position.videoId = "offline-remaster";
    reportDuration = false;
    await select(1, position.videoId, 340000);
    assert.ok(words.children[0]?.textContent);
    await clearPlayer();
    network.onLine = false;
    await select(1, position.videoId, 295000);
    assert.equal(words.children.length, 0);
    assert.equal(message.textContent, "lyricsOffline");
    reportDuration = true;
  });

  await t.test("a duration correction after reconnect keeps readable words when timing cannot be refreshed", async () => {
    network.onLine = true;
    position.videoId = "shortened-after-reconnect";
    position.durationMs = 295000;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, "Long");
    network.onLine = false;
    window.dispatchEvent(new Event("offline"));
    network.onLine = true;
    unavailable = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    const before = requests;
    position.durationMs = 293000;
    await select(1, position.videoId, position.durationMs);
    await finishRetries();
    await tick();
    unavailable = false;
    assert.ok(requests >= before + 3);
    assert.deepEqual(words.children.map((line) => line.textContent), ["Long", "End"]);
    assert.equal(words.classes.has("following"), false);
    window.dispatchEvent(new Event("online"));
    await settle();
    await tick();
    assert.equal(words.children[0]?.textContent, "Short");
    assert.equal(words.classes.has("following"), true);
  });

  for (const liveFirst of [true, false]) {
    await t.test("a learned duration constrains offline replay in a new tab, live position first: " + liveFirst, async () => {
      network.onLine = true;
      reportDuration = false;
      position.videoId = "learned-" + liveFirst;
      position.durationMs = 295000;
      await selectWithoutDuration(position.videoId);
      const original = words.children[0]?.textContent;
      assert.ok(original);
      if (liveFirst) await tick();
      network.onLine = false;
      await select(1, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.children[0]?.classes.has("now"), true);
      await select(2, position.videoId, 295001);
      assert.equal(words.children[0]?.textContent, original);
      const before = requests;
      position.durationMs = 340000;
      await select(3, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.classes.has("following"), false, "the other recording needs its own timing");
      assert.equal(words.children.length, 0);
      network.onLine = true;
      window.dispatchEvent(new Event("online"));
      await settle();
      await tick();
      assert.ok(requests > before);
      assert.notEqual(words.children[0]?.textContent, original);
      assert.equal(words.children[0]?.classes.has("now"), true);
      reportDuration = true;
      position.durationMs = 295000;
    });
  }

  await t.test("rounding an offline replay never changes the timing established at lookup", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "rounded-replay";
    position.durationMs = 295000;
    await select(1, position.videoId);
    const line = words.children[0]?.textContent;
    assert.ok(line);
    network.onLine = false;
    await clearPlayer();
    await select(2, position.videoId, 297000);
    assert.equal(words.children[0]?.textContent, line);
    position.durationMs = 299000;
    await tick();
    assert.equal(words.classes.has("following"), false);
    assert.equal(words.children[0]?.textContent, line, "a rounded clock cannot discard the stored player's words");
    await clearPlayer();
    await select(3, position.videoId, 299000);
    reportDuration = true;
    assert.equal(words.children.length, 0, "the second replay is four seconds from the original duration");
  });

  await t.test("an offline preview cannot claim an unlabelled sheet whose last line comes after the preview", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "unlabelled-then-preview";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    const line = words.children[0]?.textContent;
    assert.ok(line);
    network.onLine = false;
    await clearPlayer();
    position.durationMs = 15000;
    await select(2, position.videoId, 15000);
    await tick();
    assert.equal(words.classes.has("following"), false);
    await clearPlayer();
    position.durationMs = 295000;
    await select(1, position.videoId, 295000);
    await tick();
    reportDuration = true;
    assert.equal(words.children[0]?.textContent, line);
    assert.equal(words.classes.has("following"), true);
  });

  await t.test("an unavailable replacement in another tab cannot keep this tab's words", async () => {
    network.onLine = true;
    position.videoId = "shortened-other-tab";
    position.durationMs = 295000;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, "Long");
    unavailable = true;
    await select(2, position.videoId, 293000);
    try {
      await finishRetries();
      assert.equal(message.textContent, "lyricsUnavailable");
      assert.equal(words.children.length, 0);
    } finally {
      unavailable = false;
    }
  });

  await t.test("a live clock alone can establish the recording before the tab closes", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "live-only";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    await tick();
    assert.equal(words.classes.has("following"), true);
    await clearPlayer();
    network.onLine = false;
    await select(2, position.videoId, 340000);
    reportDuration = true;
    assert.equal(message.textContent, "lyricsOffline");
    assert.equal(words.children.length, 0);
  });

  await t.test("rounding in storage keeps the clock within range of the same cached sheet", async () => {
    network.onLine = true;
    position.videoId = "stored-rounding";
    position.durationMs = 295000;
    await select(1, position.videoId, position.durationMs);
    await tick();
    const line = words.children[0];
    assert.ok(line);
    assert.equal(line.classes.has("now"), true);
    await select(1, position.videoId, 295001);
    position.durationMs = 292000;
    await tick();
    assert.equal(line.classes.has("now"), true, "both readings fit the original 295-second recording");
    position.durationMs = 295000;
  });

  await t.test("successive live corrections cannot move the stored duration", async () => {
    network.onLine = true;
    position.videoId = "successive-clocks";
    position.durationMs = 297000;
    await select(1, position.videoId, 295000);
    await tick();
    assert.equal(words.classes.has("following"), true);
    position.durationMs = 299000;
    await tick();
    assert.equal(words.classes.has("following"), false);
    position.durationMs = 295000;
  });

  await t.test("a duration can arrive before the first words have loaded", async () => {
    network.onLine = true;
    position.videoId = "stored-while-loading";
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId);
    replyWithLyrics();
    await settle();
    await tick();
    assert.equal(words.classes.has("following"), true);
  });

  await t.test("the closest cached duration must still fit the last sung line", async () => {
    network.onLine = true;
    position.videoId = "shortened-at-end";
    await select(1, position.videoId, 295000);
    assert.equal(words.children[0]?.textContent, "Long");
    await select(1, position.videoId, 293000);
    assert.equal(words.children[0]?.textContent, "Short");
    await clearPlayer();
    network.onLine = false;
    position.durationMs = 294500;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Short");
    assert.equal(words.classes.has("following"), true);
    network.onLine = true;
    position.durationMs = 295000;
  });

  for (const fails of [false, true]) {
    await t.test("storage confirms a sheet before the first live read, refresh fails: " + fails, async () => {
      network.onLine = true;
      reportDuration = false;
      position.videoId = "stored-first-" + fails;
      position.durationMs = 295000;
      await selectWithoutDuration(position.videoId);
      const original = words.children[0]?.textContent;
      assert.ok(original);
      unavailable = fails;
      await select(1, position.videoId);
      if (fails) await finishRetries();
      unavailable = false;
      await tick();
      assert.equal(words.classes.has("following"), true);
      network.onLine = false;
      position.durationMs = 340000;
      await select(2, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.dataset["playback"], undefined);
      assert.equal(words.children.length, 0);
      assert.equal(message.textContent, "lyricsOffline");
      reportDuration = true;
      network.onLine = true;
      position.durationMs = 295000;
    });
  }

  await t.test("replacing the words while following lights the current line on the new sheet", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "delayed-replacement";
    position.durationMs = 295000;
    position.positionMs = 11000;
    // The preview's last line extends past its end. During a disconnect
    // its words can still light while the full recording's reply is pending.
    await select(1, position.videoId, 15000);
    const first = words.children[0];
    assert.ok(first);
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await select(1, position.videoId);
    network.onLine = false;
    await tick();
    network.onLine = true;
    assert.equal(first.classes.has("now"), true);
    replyWithLyrics();
    await settle();
    reportDuration = true;
    assert.notEqual(words.children[0], first);
    assert.equal(words.dataset["playback"], undefined, "the former line no longer exists");
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(words.classes.has("following"), true);
  });

  await t.test("a refresh with only plain words cannot displace a sheet that follows the player", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "refresh-to-plain";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    const before = words.children[0]?.textContent;
    assert.match(before ?? "", /^Take /);
    reportDuration = true;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, before);
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("an online preview refresh preserves the longer provisional sheet for offline use", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "refresh-for-preview";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    const full = words.children[0]?.textContent;
    assert.ok(full);
    reportDuration = true;
    position.durationMs = 15000;
    await select(1, position.videoId, 15000);
    await tick();
    assert.equal(words.children[0]?.textContent, "Preview");
    assert.equal(words.classes.has("following"), true);
    await clearPlayer();
    network.onLine = false;
    position.durationMs = 295000;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, full);
    assert.equal(words.classes.has("following"), true);
    network.onLine = true;
  });

  await t.test("a cached sheet first timed on offline replay cannot follow another recording", async () => {
    position.videoId = "offline-then-longer";
    position.durationMs = 295000;
    reportDuration = false;
    await selectWithoutDuration(position.videoId);
    const original = words.children[0]?.textContent;
    assert.ok(original);
    await clearPlayer();
    network.onLine = false;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, original);
    assert.equal(words.classes.has("following"), true);
    position.durationMs = 340000;
    await select(2, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.dataset["playback"], undefined);
    assert.equal(message.textContent, "lyricsOffline");
    reportDuration = true;
    network.onLine = true;
    position.durationMs = 295000;
  });

  await t.test("live rounding between identical cached sheets leaves the same line in place", async () => {
    position.videoId = "identical-rounding";
    position.positionMs = 11000;
    position.durationMs = 290000;
    await select(1, position.videoId, position.durationMs);
    await clearPlayer();
    position.durationMs = 295000;
    await select(1, position.videoId, position.durationMs);
    await tick();
    const line = words.children[0];
    assert.ok(line);
    assert.equal(line.classes.has("now"), true);
    const before = line.scrolls;
    position.durationMs = 292000;
    await tick();
    assert.equal(words.children[0], line);
    assert.equal(line.classes.has("now"), true);
    assert.equal(line.scrolls, before);
    position.durationMs = 295000;
  });

  await t.test("the corrected duration also governs retries after the network comes back", async () => {
    position.videoId = "corrected-last-line";
    position.durationMs = 294800;
    position.positionMs = 11000;
    reportDuration = true;
    await select(1, position.videoId, position.durationMs);
    assert.equal(words.children[0]?.textContent, "Long");
    network.onLine = false;
    position.durationMs = 295000;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
    const before = requests;
    network.onLine = true;
    reportDuration = false;
    window.dispatchEvent(new Event("online"));
    await settle();
    await tick();
    reportDuration = true;
    assert.equal(words.children[0]?.textContent, "Long");
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(requests, before);
  });

  for (const labelled of [true, false]) {
    await t.test("a corrected clock can precede reconnect and storage, labelled sheet: " + labelled, async () => {
      network.onLine = true;
      position.videoId = "corrected-last-line-" + (labelled ? "labelled" : "unknown");
      position.durationMs = 294800;
      position.positionMs = 11000;
      reportDuration = true;
      await select(1, position.videoId, position.durationMs);
      await tick();
      const line = words.children[0];
      assert.ok(line);
      assert.equal(line.textContent, "Long");
      assert.equal(line.classes.has("now"), false);
      network.onLine = false;
      window.dispatchEvent(new Event("offline"));
      position.durationMs = 295000;
      await tick();
      assert.equal(line.classes.has("now"), true);
      const before = requests;
      network.onLine = true;
      reportDuration = false;
      window.dispatchEvent(new Event("online"));
      await settle();
      await select(1, position.videoId, position.durationMs);
      await tick();
      reportDuration = true;
      assert.equal(words.children[0], line);
      assert.equal(line.classes.has("now"), true);
      assert.equal(line.scrolls, 1);
      assert.equal(requests, before);
    });
  }

  await t.test("YouTube Music without a recording length can supply a full sheet during a preview", async () => {
    network.onLine = true;
    position.videoId = "FTQbiNvZqaY";
    position.durationMs = 30000;
    position.positionMs = 11000;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.classes.has("following"), false);
    network.onLine = false;
    await clearPlayer();
    position.durationMs = 295000;
    await select(2, position.videoId, position.durationMs);
    await tick();
    network.onLine = true;
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a corrected clock also wins while a retry for the old duration is in flight", async () => {
    network.onLine = true;
    reportDuration = true;
    position.videoId = "corrected-last-line-pending";
    position.durationMs = 294800;
    await select(1, position.videoId, position.durationMs);
    const line = words.children[0];
    assert.ok(line);
    assert.equal(line.textContent, "Long");
    network.onLine = false;
    window.dispatchEvent(new Event("offline"));
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    const before = requests;
    network.onLine = true;
    reportDuration = false;
    window.dispatchEvent(new Event("online"));
    await settle();
    assert.ok(requests > before);
    const retry = signals.at(-1);
    position.durationMs = 295000;
    await tick();
    assert.equal(line.classes.has("now"), true);
    assert.equal(retry?.aborted, true, "the corrected clock cancels the obsolete timing request");
    replyWithLyrics();
    await settle();
    await tick();
    reportDuration = true;
    assert.equal(words.children[0], line);
    assert.equal(line.scrolls, 1);
    assert.equal(line.classes.has("now"), true);
  });

  await t.test("a plain retry before the next clock cannot discard timing that can recover", async () => {
    network.onLine = true;
    position.videoId = "corrected-last-line-retry-unknown";
    position.durationMs = 294800;
    reportDuration = true;
    await select(1, position.videoId, position.durationMs);
    await tick();
    const line = words.children[0];
    assert.ok(line);
    assert.equal(line.textContent, "Long");
    network.onLine = false;
    window.dispatchEvent(new Event("offline"));
    const before = requests;
    reportDuration = false;
    network.onLine = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    assert.ok(requests > before);
    position.durationMs = 295000;
    await tick();
    reportDuration = true;
    assert.equal(words.children[0], line);
    assert.equal(line.classes.has("now"), true);
    await select(1, position.videoId);
    await tick();
    assert.equal(line.scrolls, 1);
    network.onLine = false;
    await clearPlayer();
    await select(1, position.videoId);
    await tick();
    network.onLine = true;
    assert.equal(words.children[0]?.textContent, "Long");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a connection loss during replay leaves the matching preview lookup available", async () => {
    network.onLine = true;
    position.videoId = "ytm-replay";
    position.durationMs = 30000;
    position.positionMs = 11000;
    await select(1, position.videoId, position.durationMs);
    assert.equal(words.children[0]?.textContent, "Full");
    await clearPlayer();
    const before = requests;
    position.durationMs = 295000;
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await select(1, position.videoId);
    assert.ok(requests > before);
    network.onLine = false;
    window.dispatchEvent(new Event("offline"));
    await tick();
    const during = words.children[0];
    unavailable = true;
    replyWithLyrics();
    await settle();
    await finishRetries();
    await tick();
    unavailable = false;
    network.onLine = true;
    assert.equal(during?.textContent, "Full");
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("closing the player during a lookup prevents a late answer from entering the cache", async () => {
    network.onLine = true;
    position.videoId = "closed-during-lookup";
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await select(1, position.videoId);
    await clearPlayer();
    const before = sessionReads;
    replyWithLyrics();
    await settle();
    assert.equal(sessionReads, before, "a cancelled answer needs no session read");
    network.onLine = false;
    await select(1, position.videoId);
    assert.equal(words.children.length, 0);
    assert.equal(message.textContent, "lyricsOffline");
    network.onLine = true;
  });

  for (const interrupted of ["closed", "offline"]) {
    await t.test("a provisional preview needs a new full lookup after the player was " + interrupted, async () => {
      network.onLine = true;
      position.videoId = "preview-different-timing-" + interrupted;
      position.durationMs = 30000;
      position.positionMs = 11828;
      await select(1, position.videoId, position.durationMs);
      assert.equal(words.children[0]?.textContent, "Preview");
      position.durationMs = 295200;
      if (interrupted === "closed") {
        pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
        await select(1, position.videoId, position.durationMs);
        await clearPlayer();
        replyWithLyrics();
        await settle();
      } else {
        network.onLine = false;
        await select(1, position.videoId, position.durationMs);
        await tick();
        assert.equal(words.children[0]?.textContent, "Preview");
      }
      const before = requests;
      network.onLine = true;
      if (interrupted === "closed") await select(1, position.videoId, position.durationMs);
      else window.dispatchEvent(new Event("online"));
      await settle();
      await tick();
      assert.ok(requests > before, "the preview is only a fallback");
      assert.equal(words.children[0]?.textContent, "Recording");
      assert.equal(words.children[0]?.classes.has("now"), false);
      position.positionMs = 14200;
      await tick();
      assert.equal(words.children[0]?.classes.has("now"), true);
      await clearPlayer();
      await select(1, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.children[0]?.textContent, "Recording");
      assert.equal(requests, before + 1);
    });
  }

  for (const source of ["inferred", "declared", "clock-inferred", "clock-declared"]) {
    await t.test("a preview length learned after lookup keeps its offline words, duration " + source, async () => {
      network.onLine = true;
      position.videoId = "preview-different-timing-late-" + source;
      position.durationMs = 30000;
      await selectWithoutDuration(position.videoId);
      assert.equal(words.children[0]?.textContent, "Preview");
      const clockOnly = source.startsWith("clock-");
      if (!clockOnly) await select(1, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.classes.has("following"), false);
      if (clockOnly) await clearPlayer();
      position.durationMs = 295200;
      await select(1, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.children[0]?.textContent, "Recording");
      network.onLine = false;
      for (const length of [29999, 30000, 30001]) {
        await clearPlayer();
        position.durationMs = length;
        await select(2, position.videoId, length);
        await tick();
        assert.equal(words.children[0]?.textContent, "Preview");
        assert.equal(words.classes.has("following"), false);
      }
      network.onLine = true;
    });
  }

  await t.test("only the player that supplied a clock can keep offline preview words", async () => {
    network.onLine = true;
    reportDuration = true;
    position.videoId = "unmeasured-recording";
    position.durationMs = 340000;
    await selectWithoutDuration(position.videoId);
    assert.ok(words.children[0]?.textContent);
    await clearPlayer();

    position.videoId = "separate-preview";
    position.durationMs = 30000;
    await selectWithoutDuration(position.videoId);
    const writes = stateWrites.mock.callCount();
    await tick();
    assert.ok(words.classes.has("following"));
    assert.equal(stateWrites.mock.callCount(), writes, "a matching clock needs no refresh");
    await clearPlayer();

    network.onLine = false;
    position.videoId = "unmeasured-recording";
    await select(2, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children.length, 0, "the 340 s recording was never heard as a preview");
    assert.equal(message.textContent, "lyricsOffline");
    network.onLine = true;
  });

  await t.test("a live clock can recover a full lookup interrupted after a late preview", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing-reopen";
    position.positionMs = 11828;
    position.durationMs = 30000;
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId, position.durationMs);
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    position.durationMs = 295200;
    await select(1, position.videoId, position.durationMs);
    await clearPlayer();
    replyWithLyrics();
    await settle();
    const before = requests;
    await selectWithoutDuration(position.videoId);
    await tick();
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(requests, before + 1);
    assert.equal(words.children[0]?.textContent, "Recording");
    assert.equal(words.children[0]?.classes.has("now"), false);
    position.positionMs = 14200;
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(requests, before + 1);
  });

  for (const initial of ["known", "late", "repeated", "closed early", "closed early short sheet", "cancelled"]) {
    for (const first of ["clock", "storage"]) {
      await t.test("an interrupted lookup keeps preview timing off until confirmed, " + initial + " preview and " + first + " first", async () => {
        network.onLine = true;
        position.videoId = "preview-different-timing-" + initial + "-" + first;
        position.positionMs = 11828;
        position.durationMs = 30000;
        if (initial !== "known") await selectWithoutDuration(position.videoId);
        if (initial.startsWith("closed early") || initial === "cancelled") await clearPlayer();
        if (initial === "cancelled") pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
        await select(1, position.videoId, position.durationMs);
        if (initial === "repeated" || initial.startsWith("closed early")) {
          await clearPlayer();
          await select(1, position.videoId, position.durationMs);
        }
        if (initial !== "cancelled") pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
        position.durationMs = 295200;
        await select(1, position.videoId, position.durationMs);
        await clearPlayer();
        replyWithLyrics();
        await settle();
        await selectWithoutDuration(position.videoId);
        const before = requests;
        pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
        if (first === "clock") await tick();
        await select(1, position.videoId, position.durationMs);
        await tick();
        const lit = words.children[0]?.classes.has("now");
        const clock = words.dataset["playback"];
        replyWithLyrics();
        await settle();
        assert.equal(requests, before + 1, "only the full lookup can confirm its timing");
        assert.equal(lit, false, "the preview must not light during the full lookup");
        assert.equal(clock, undefined);
        assert.equal(words.children[0]?.textContent, "Recording");
        await tick();
        assert.equal(words.children[0]?.classes.has("now"), false);
        position.positionMs = 14200;
        await tick();
        assert.equal(words.children[0]?.classes.has("now"), true);
      });
    }
  }

  await t.test("a durationless replay still needs full timing after the preview words change", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing-edited";
    position.positionMs = 11828;
    position.durationMs = 30000;
    await select(1, position.videoId, 30000);
    assert.equal(words.children[0]?.textContent, "Preview");
    await clearPlayer();
    position.durationMs = 295200;
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children[0]?.textContent, "Edited");
    const before = requests;
    await tick();
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(requests, before + 1);
    assert.equal(words.children[0]?.textContent, "Recording");
    assert.equal(words.children[0]?.classes.has("now"), false);
  });

  await t.test("an unlabelled result from the full lookup can follow after a preview", async () => {
    network.onLine = true;
    position.videoId = "ytm-confirmed-without-label";
    position.positionMs = 11000;
    position.durationMs = 30000;
    await select(1, position.videoId, 30000);
    await clearPlayer();
    position.durationMs = 295000;
    await select(1, position.videoId);
    const before = requests;
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
    window.dispatchEvent(new Event("online"));
    await settle();
    assert.equal(requests, before, "the full lookup already checked the timing");
  });

  await t.test("reopening before either player reports a length does not imply a preview", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "reopened-without-length";
    position.positionMs = 11000;
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    await clearPlayer();
    const before = requests;
    await selectWithoutDuration(position.videoId);
    await tick();
    assert.equal(requests, before, "the first clock fits all lines");
    assert.equal(words.children[0]?.classes.has("now"), true);
    reportDuration = true;
  });

  await t.test("an idle tab without a duration cannot invalidate the original player's timing", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "idle-player";
    position.positionMs = 11000;
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    const before = requests;
    await clearPlayer();
    await selectWithoutDuration(position.videoId, 2);
    await clearPlayer();
    await selectWithoutDuration(position.videoId);
    await tick();
    reportDuration = true;
    assert.equal(requests, before);
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("another video's preview cannot invalidate the first full clock", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "full-song-closed";
    position.positionMs = 11000;
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    await clearPlayer();
    await select(2, "another-video", 30000);
    await clearPlayer();
    const before = requests;
    await selectWithoutDuration(position.videoId);
    await tick();
    reportDuration = true;
    assert.equal(requests, before);
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a longer recording is not evidence of an earlier preview", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "two-full-versions";
    position.durationMs = 340000;
    await select(1, position.videoId, position.durationMs);
    await clearPlayer();
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    const before = requests;
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(requests, before, "both versions include the last line");
    reportDuration = true;
  });

  await t.test("rechecking borrowed words clears the offline highlight while the full timing loads", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing-offline-highlight";
    position.durationMs = 30000;
    position.positionMs = 11828;
    await select(1, position.videoId, position.durationMs);
    await clearPlayer();
    network.onLine = false;
    position.durationMs = 295200;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    network.onLine = true;
    window.dispatchEvent(new Event("online"));
    await tick();
    const during = words.children[0]?.classes.has("now");
    const clock = words.dataset["playback"];
    replyWithLyrics();
    await settle();
    assert.equal(during, false);
    assert.equal(clock, undefined);
    assert.equal(words.children[0]?.textContent, "Recording");
  });

  await t.test("a full duration supplied by the site needs no second lookup after a preview", async () => {
    network.onLine = true;
    reportDuration = true;
    position.videoId = "labelled-preview";
    position.durationMs = 295000;
    position.positionMs = 11000;
    await select(1, position.videoId, 30000);
    const preview = words.children[0]?.textContent;
    assert.ok(preview);
    const before = requests;
    await select(1, position.videoId);
    await tick();
    const writes = stateWrites.mock.callCount();
    window.dispatchEvent(new Event("online"));
    await settle();
    assert.equal(stateWrites.mock.callCount(), writes, "the confirmed timing needs no refresh");
    assert.equal(words.children[0]?.textContent, preview);
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(requests, before);
  });

  await t.test("an unlabelled sheet stays readable during a new tab's first full lookup", async () => {
    network.onLine = true;
    reportDuration = false;
    position.videoId = "new-tab-late-length";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    const first = words.children[0]?.textContent;
    assert.ok(first);
    await clearPlayer();
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await select(2, position.videoId);
    const during = words.children[0]?.textContent;
    replyWithLyrics();
    await settle();
    assert.equal(during, first);
    assert.notEqual(words.children[0]?.textContent, first);
    reportDuration = true;
  });

  await t.test("timing inferred from a preview cannot displace a successful full recording lookup", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing";
    position.durationMs = 30000;
    position.positionMs = 11828;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Preview");
    assert.equal(words.classes.has("following"), false);
    for (const online of [true, false]) {
      network.onLine = online;
      position.durationMs = 295200;
      position.positionMs = 11828;
      await select(1, position.videoId, position.durationMs);
      assert.equal(words.children[0]?.textContent, "Recording");
      await tick();
      assert.equal(words.children[0]?.textContent, "Recording", "a clock poll must keep the chosen sheet");
      assert.equal(words.children[0]?.classes.has("now"), false);
      position.positionMs = 14200;
      await tick();
      assert.equal(words.children[0]?.classes.has("now"), true);
      await clearPlayer();
      network.onLine = false;
      position.durationMs = 30001;
      await select(2, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.children[0]?.textContent, "Preview");
      assert.equal(words.children[1]?.textContent, "End");
      assert.equal(words.classes.has("following"), false);
      await clearPlayer();
    }
    network.onLine = true;
    position.durationMs = 295000;
    position.positionMs = 11000;
  });

  await t.test("a successful full lookup keeps the preview's words readable offline", async () => {
    network.onLine = true;
    position.videoId = "ytm-preview-replay";
    position.durationMs = 30000;
    position.positionMs = 11000;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.classes.has("following"), false);
    const before = requests;
    position.durationMs = 295000;
    await select(1, position.videoId);
    await tick();
    assert.ok(requests > before);
    assert.equal(words.children[0]?.classes.has("now"), true);
    network.onLine = false;
    await clearPlayer();
    for (const duration of [30000, 30001]) {
      position.durationMs = duration;
      await select(2, position.videoId, duration);
      await tick();
      assert.equal(words.children[0]?.textContent, "Full");
      assert.equal(words.children.length, 2);
      assert.equal(words.classes.has("following"), false);
      assert.equal(words.dataset["playback"], undefined);
      await clearPlayer();
    }
    position.durationMs = 295000;
    await select(1, position.videoId);
    await tick();
    network.onLine = true;
    assert.equal(words.children[0]?.classes.has("now"), true);
  });

  await t.test("a preview cannot supply the duration of a longer sheet", async () => {
    network.onLine = true;
    position.videoId = "preview-unknown-length";
    position.durationMs = 30000;
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.classes.has("following"), false);
    network.onLine = false;
    position.durationMs = 295000;
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.children[0]?.classes.has("now"), true);
    await clearPlayer();
    // Borrowing timing offline must leave the original preview readable,
    // including when its clock is rounded differently on the next visit.
    position.durationMs = 30001;
    await select(1, position.videoId, position.durationMs);
    await tick();
    position.durationMs = 295000;
    network.onLine = true;
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.classes.has("following"), false);
  });

  await t.test("a stored correction between identical sheets leaves the line in place", async () => {
    position.videoId = "identical-stored";
    position.durationMs = 294000;
    await select(1, position.videoId, position.durationMs);
    await clearPlayer();
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId);
    await tick();
    const line = words.children[0];
    assert.ok(line);
    assert.equal(line.classes.has("now"), true);
    const before = line.scrolls;
    await select(1, position.videoId, 294499);
    await tick();
    assert.equal(words.children[0], line);
    assert.equal(line.classes.has("now"), true);
    assert.equal(line.scrolls, before);
  });

  await t.test("plain lyrics use their known recording length on offline replay", async () => {
    network.onLine = true;
    position.videoId = "plain-longer-recording";
    await select(1, position.videoId, 295000);
    assert.equal(words.children[0]?.textContent, "Still here");
    network.onLine = false;
    await clearPlayer();
    await select(2, position.videoId, 340000);
    network.onLine = true;
    assert.equal(words.children.length, 0);
    assert.equal(message.textContent, "lyricsOffline");
  });

  await t.test("invalid timing clears the current highlight before the next position reply", async () => {
    position.durationMs = 295000;
    position.videoId = "shortened-before-poll";
    await select(1, position.videoId);
    await tick();
    assert.equal(words.children[0]?.classes.has("now"), true);
    network.onLine = false;
    await select(1, position.videoId, 293000);
    network.onLine = true;
    assert.equal(words.dataset["playback"], undefined);
    assert.equal(words.children[0]?.classes.has("now"), false);
    assert.equal(words.children[0]?.textContent, "Long");
  });

  for (const first of ["clock", "storage"]) {
    await t.test("a late duration rules out another tab's offline recording, " + first + " first", async () => {
      network.onLine = true;
      reportDuration = false;
      position.videoId = "late-remaster-" + first;
      position.positionMs = 11000;
      position.durationMs = 295000;
      await selectWithoutDuration(position.videoId);
      await tick();
      assert.equal(words.classes.has("following"), true);
      await clearPlayer();
      // A more recent entry has the new duration, but belongs to another song.
      await select(3, "unrelated-" + first, 340000);
      await clearPlayer();

      network.onLine = false;
      position.durationMs = 340000;
      await selectWithoutDuration(position.videoId, 2);
      assert.ok(words.children.length);
      if (first === "clock") await tick();
      else await select(2, position.videoId, position.durationMs);
      assert.equal(words.children.length, 0);
      assert.equal(message.textContent, "lyricsOffline");
      await select(2, position.videoId, position.durationMs);
      await tick();
      assert.equal(words.dataset["playback"], undefined);
      assert.equal(words.children.length, 0);
      network.onLine = true;
      window.dispatchEvent(new Event("online"));
      await settle();
      await tick();
      assert.equal(words.classes.has("following"), true);
      reportDuration = true;
      position.durationMs = 295000;
    });
  }

  await t.test("a duration learned for plain words rules out another recording offline", async () => {
    network.onLine = true;
    position.videoId = "plain-late-recording";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId, 295000);
    assert.equal(words.children[0]?.textContent, "Still here");
    await clearPlayer();
    network.onLine = false;
    position.durationMs = 340000;
    await selectWithoutDuration(position.videoId, 2);
    assert.equal(words.children[0]?.textContent, "Still here");
    await select(2, position.videoId, position.durationMs);
    const offline = message.textContent;
    const count = words.children.length;
    network.onLine = true;
    const before = requests;
    window.dispatchEvent(new Event("online"));
    await settle();
    await tick();
    position.durationMs = 295000;
    assert.equal(count, 0);
    assert.equal(offline, "lyricsOffline");
    assert.equal(requests, before + 1);
    assert.equal(words.classes.has("following"), true);
  });

  await t.test("plain words acquire the first known duration even after the original player closes", async () => {
    network.onLine = true;
    position.videoId = "plain-late-recording-reopened";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children[0]?.textContent, "Still here");
    await clearPlayer();
    const before = requests;
    await select(1, position.videoId, 295000);
    assert.equal(requests, before);
    assert.equal(words.children[0]?.textContent, "Still here");
    await clearPlayer();
    network.onLine = false;
    position.durationMs = 340000;
    await select(2, position.videoId, 340000);
    const count = words.children.length;
    network.onLine = true;
    window.dispatchEvent(new Event("online"));
    await settle();
    await tick();
    position.durationMs = 295000;
    assert.equal(count, 0);
    assert.equal(requests, before + 1);
    assert.equal(words.classes.has("following"), true);
  });

  for (const first of ["clock", "storage", "known"]) {
    await t.test("a later preview cannot revoke established timing on reconnect, " + first + " first", async () => {
      network.onLine = true;
      reportDuration = false;
      position.videoId = "refresh-to-plain-" + first;
      position.positionMs = 11000;
      position.durationMs = 295000;
      if (first !== "known") await selectWithoutDuration(position.videoId);
      if (first === "clock") await tick();
      await select(1, position.videoId);
      await tick();
      assert.equal(words.children[0]?.classes.has("now"), true);
      const line = words.children[0]?.textContent;
      network.onLine = false;
      position.durationMs = 30000;
      await select(2, position.videoId, 30000);
      await tick();
      position.durationMs = 295000;
      await select(1, position.videoId);
      await tick();
      assert.equal(words.children[0]?.classes.has("now"), true);
      const before = requests;
      reportDuration = true;
      network.onLine = true;
      window.dispatchEvent(new Event("online"));
      await settle();
      await tick();
      assert.equal(words.children[0]?.textContent, line);
      assert.equal(words.children[0]?.classes.has("now"), true);
      assert.equal(requests, before);
    });
  }

  await t.test("a cancelled preview still precedes a new lookup after an unrelated instrumental result", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing-after-instrumental";
    position.positionMs = 11828;
    position.durationMs = 340000;
    instrumental = true;
    await select(1, position.videoId, 340000);
    instrumental = false;
    await clearPlayer();
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    position.durationMs = 30000;
    await select(2, position.videoId, 30000);
    await clearPlayer();
    replyWithLyrics();
    await settle();
    position.durationMs = 295200;
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children[0]?.textContent, "Preview");
    const before = requests;
    await tick();
    await select(1, position.videoId, position.durationMs);
    await tick();
    assert.equal(requests, before + 1);
    assert.equal(words.children[0]?.textContent, "Recording");
    assert.equal(words.children[0]?.classes.has("now"), false);
  });

  for (const first of ["known", "clock", "storage"]) {
    await t.test("the original preview can report its duration during another tab's full lookup, " + first, async () => {
      network.onLine = true;
      position.videoId = "preview-different-timing-late-other-tab-" + first;
      position.positionMs = 11828;
      position.durationMs = 30000;
      await selectWithoutDuration(position.videoId);
      assert.equal(words.children[0]?.textContent, "Preview");
      pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
      position.durationMs = 295000;
      if (first !== "known") await selectWithoutDuration(position.videoId, 2);
      if (first === "clock") await tick();
      await select(2, position.videoId);
      position.durationMs = 30000;
      await select(1, position.videoId, 30000);
      network.onLine = false;
      position.durationMs = 295000;
      await select(2, position.videoId);
      replyWithLyrics();
      await settle();
      const before = requests;
      network.onLine = true;
      window.dispatchEvent(new Event("online"));
      await settle();
      await tick();
      assert.equal(requests, before + 1);
      assert.equal(words.children[0]?.textContent, "Recording");
      assert.equal(words.children[0]?.classes.has("now"), false);
    });
  }

  await t.test("a late duration offline keeps plain lyrics received before the next site finishes", async () => {
    network.onLine = true;
    position.videoId = "plain-before-disconnect";
    position.durationMs = 295000;
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    const before = requests;
    await selectWithoutDuration(position.videoId);
    assert.equal(requests, before + 2);
    network.onLine = false;
    window.dispatchEvent(new Event("offline"));
    await select(1, position.videoId);
    assert.equal(JSON.parse(words.dataset["recording"] ?? "{}").lengthMs, 295000);
    replyWithLyrics();
    await settle();
    assert.equal(words.children[0]?.textContent, "Still here");
    await select(2, position.videoId, 340000);
    assert.equal(words.children.length, 0, "the recovered words belong to the first recording");
    network.onLine = true;
  });

  await t.test("a late duration offline can select a cached recording without any lookup", async () => {
    position.videoId = "offline-empty-before-duration";
    await select(1, position.videoId);
    const original = words.children[0]?.textContent;
    assert.ok(original);
    await clearPlayer();
    network.onLine = false;
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children.length, 0);
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, original);
    network.onLine = true;
  });

  await t.test("a new offline song cannot inherit an unfinished lookup", async () => {
    position.videoId = "plain-before-disconnect";
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await select(1, position.videoId, 450000);
    network.onLine = false;
    await select(2, "unrelated-offline-song");
    replyWithLyrics();
    await settle();
    assert.equal(words.children.length, 0);
    network.onLine = true;
  });

  for (const offlineFirst of [false, true]) {
    await t.test("borrowed words follow only the first full recording heard offline, offline first " + offlineFirst, async () => {
      network.onLine = true;
      position.videoId = "preview-different-timing-borrowed-" + offlineFirst;
      position.durationMs = 30000;
      position.positionMs = 11828;
      await select(1, position.videoId, position.durationMs);
      assert.equal(words.children[0]?.textContent, "Preview");
      pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
      if (offlineFirst) network.onLine = false;
      position.durationMs = 295000;
      await select(1, position.videoId);
      network.onLine = false;
      window.dispatchEvent(new Event("offline"));
      await tick();
      assert.equal(words.children[0]?.classes.has("now"), true);
      position.durationMs = 340000;
      await select(1, position.videoId, position.durationMs);
      replyWithLyrics();
      await settle();
      await tick();
      const other = words.children.length;
      const clock = words.dataset["playback"];
      position.durationMs = 295000;
      await select(1, position.videoId);
      await tick();
      network.onLine = true;
      assert.equal(other, 0);
      assert.equal(clock, undefined);
      assert.equal(words.children[0]?.classes.has("now"), true);
      window.dispatchEvent(new Event("online"));
      await settle();
      assert.equal(words.children[0]?.textContent, "Recording");
    });
  }

  await t.test("a late duration before going offline keeps plain words from the first site", async () => {
    network.onLine = true;
    position.videoId = "plain-duration-first";
    position.durationMs = 295000;
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    const before = requests;
    await selectWithoutDuration(position.videoId);
    assert.equal(requests, before + 2);
    unavailable = true;
    await select(1, position.videoId);
    network.onLine = false;
    window.dispatchEvent(new Event("offline"));
    replyWithLyrics();
    await settle();
    await finishRetries();
    const plain = words.children[0]?.textContent;
    unavailable = false;
    await select(2, position.videoId, 340000);
    network.onLine = true;
    assert.equal(plain, "Still here");
    assert.equal(words.children.length, 0);
  });

  await t.test("a first duration arriving during a request ranks the returned copies without a second search", async () => {
    network.onLine = true;
    await clearPlayer();
    position.videoId = "nearby-in-flight";
    position.durationMs = 295000;
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    const before = requests;
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId);
    replyWithLyrics();
    await settle();
    await tick();
    assert.equal(words.children[0]?.textContent, "Sheet 295");
    assert.equal(words.children[0]?.classes.has("now"), true);
    assert.equal(requests, before + 1);
  });

  await t.test("a player opened offline can report its length without a pending request", async () => {
    network.onLine = false;
    position.videoId = "offline-no-request";
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId);
    const displayed = JSON.parse(words.dataset["recording"] ?? "{}").lengthMs;
    network.onLine = true;
    assert.equal(displayed, 295000);
    assert.equal(message.textContent, "lyricsOffline");
  });

  await t.test("a first duration can select an exact cached sheet during a new lookup", async () => {
    network.onLine = true;
    position.videoId = "identified-before-reply";
    await select(1, position.videoId);
    const original = words.children[0]?.textContent;
    assert.ok(original);
    await clearPlayer();
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId);
    const whileWaiting = words.children[0]?.textContent;
    replyWithLyrics();
    await settle();
    assert.equal(whileWaiting, original);
    assert.equal(words.children[0]?.textContent, original);
  });

  await t.test("a shorter recording rules out borrowed timing while its lookup is pending", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing-shortened";
    position.durationMs = 30000;
    await select(1, position.videoId, 30000);
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    position.durationMs = 261000;
    await select(1, position.videoId, position.durationMs);
    assert.equal(words.children[0]?.textContent, "Preview");
    position.durationMs = 259000;
    await select(1, position.videoId, position.durationMs);
    const whileWaiting = words.children.length;
    replyWithLyrics();
    await settle();
    position.durationMs = 295000;
    assert.equal(whileWaiting, 0);
  });

  await t.test("a late full length offline rules out a shorter take even if the search listed both", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing-offline-short sheet";
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId, 30000);
    await clearPlayer();
    network.onLine = false;
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children[0]?.textContent, "Preview");
    await select(1, position.videoId, 295000);
    assert.equal(words.children.length, 0);
    assert.equal(message.textContent, "lyricsOffline");
    network.onLine = true;
  });

  await t.test("a replay with a different duration replaces the site's stated timing", async () => {
    network.onLine = true;
    reportDuration = true;
    position.videoId = "labelled-replay";
    position.durationMs = 295000;
    await selectWithoutDuration(position.videoId);
    const first = words.children[0]?.textContent;
    await select(1, position.videoId);
    await clearPlayer();
    await selectWithoutDuration(position.videoId);
    assert.equal(words.children[0]?.textContent, first);
    position.durationMs = 340000;
    await select(1, position.videoId, position.durationMs);
    assert.notEqual(words.children[0]?.textContent, first);
    assert.ok(words.children[0]?.textContent);
    position.durationMs = 295000;
  });

  await t.test("the original player's late length constrains its words even if reselection stops", async () => {
    network.onLine = true;
    position.videoId = "preview-different-timing-late-first";
    await selectWithoutDuration(position.videoId);
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    await select(1, position.videoId, 295000);
    assert.equal(words.children[0]?.textContent, "Preview");
    await clearPlayer();
    replyWithLyrics();
    await settle();
    network.onLine = false;
    await select(2, position.videoId, 340000);
    assert.equal(words.children.length, 0);
    network.onLine = true;
  });

  await t.test("a clock during a pending online lookup cannot claim a preview's timing", async () => {
    network.onLine = true;
    position.videoId = "preview-unknown-length-pending";
    position.durationMs = 30000;
    await select(1, position.videoId, position.durationMs);
    assert.equal(words.children[0]?.textContent, "Full");
    pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
    position.durationMs = 295000;
    await select(2, position.videoId);
    await tick();
    const during = words.classes.has("following");
    await clearPlayer();
    replyWithLyrics();
    await settle();
    network.onLine = false;
    position.durationMs = 340000;
    await select(3, position.videoId, position.durationMs);
    await tick();
    assert.equal(during, false);
    assert.equal(words.children[0]?.textContent, "Full");
    assert.equal(words.classes.has("following"), true);
    position.durationMs = 295000;
    network.onLine = true;
  });

  await t.test("a matching online replay fixes the recording before the clock arrives", async () => {
    network.onLine = true;
    position.videoId = "online-storage-without-clock";
    reportDuration = false;
    await selectWithoutDuration(position.videoId);
    const original = words.children[0]?.textContent;
    assert.ok(original);
    await clearPlayer();
    const before = requests;
    await select(1, position.videoId, 295000);
    assert.equal(words.children[0]?.textContent, original);
    assert.equal(requests, before);
    await clearPlayer();
    network.onLine = false;
    await select(2, position.videoId, 340000);
    reportDuration = true;
    network.onLine = true;
    assert.equal(words.children.length, 0);
  });

  for (const first of ["clock", "storage"]) {
    await t.test("a confirmed replay keeps its duration after closing before the first clock, " + first + " first", async (trial) => {
      trial.after(() => {
        network.onLine = true;
        reportDuration = true;
        position.durationMs = 295000;
      });
      network.onLine = true;
      position.videoId = "closed-before-first-clock-" + first;
      position.durationMs = 295000;
      reportDuration = false;
      await selectWithoutDuration(position.videoId);
      const original = words.children[0]?.textContent;
      assert.ok(original);
      await clearPlayer();
      const before = requests;
      await select(1, position.videoId);
      assert.equal(words.children[0]?.textContent, original);
      await clearPlayer();

      network.onLine = false;
      position.durationMs = 340000;
      await selectWithoutDuration(position.videoId, 2);
      assert.equal(words.children[0]?.textContent, original);
      if (first === "clock") await tick();
      else await select(2, position.videoId, position.durationMs);
      assert.equal(words.children.length, 0);
      assert.equal(message.textContent, "lyricsOffline");
      await clearPlayer();
      await select(2, position.videoId, position.durationMs);
      assert.equal(words.children.length, 0);
      await clearPlayer();
      position.durationMs = 295000;
      await select(1, position.videoId);
      await tick();
      assert.equal(words.children[0]?.textContent, original);
      assert.equal(words.classes.has("following"), true);
      assert.equal(requests, before);
    });
  }

  await t.test("an offline replay binds cached timing before the first position reply", async () => {
    position.videoId = "offline-storage-without-clock";
    position.durationMs = 295000;
    reportDuration = false;
    await selectWithoutDuration(position.videoId);
    const original = words.children[0]?.textContent;
    assert.ok(original);
    await clearPlayer();
    network.onLine = false;
    await select(1, position.videoId);
    assert.equal(words.children[0]?.textContent, original);
    await clearPlayer();
    position.durationMs = 340000;
    await select(2, position.videoId, position.durationMs);
    assert.equal(words.children.length, 0);
    assert.equal(message.textContent, "lyricsOffline");
    network.onLine = true;
    reportDuration = true;
    position.durationMs = 295000;
  });

  await t.test("a duration update shares each LRCLIB attempt without blocking a real retry", async (trial) => {
    await clearPlayer();
    network.onLine = true;
    position.videoId = "retry-after-duration";
    position.durationMs = 295000;
    let attempts = 0;
    trial.mock.method(globalThis, "fetch", async () => {
      attempts++;
      if (attempts <= 2) return new Response(null, { status: 503 });
      return Response.json([340, 295].map((duration) => ({
        trackName: "Song", artistName: "Band", duration, syncedLyrics: `[00:10.00]Take ${duration}`,
      })));
    });
    await selectWithoutDuration(position.videoId);
    await select(1, position.videoId);
    assert.equal(attempts, 1);
    await finishRetries();
    assert.equal(words.children[0]?.textContent, "Take 295");
    assert.equal(attempts, 3);
  });

  const completedSearches = ["completed video", "completed LRCLIB", "completed NetEase"];
  for (const scenario of ["search", "video", "words", "NetEase", "bare title", ...completedSearches,
      "single video", "single LRCLIB", "duplicate video", "unrelated video", "duplicate NetEase", "unlabelled NetEase",
      ...completedSearches.map((name) => "offline " + name),
      ...["clock", "storage"].flatMap((order) =>
        ["video", "LRCLIB", "NetEase"].flatMap((site) => ["first " + order + " " + site, "disconnected " + order + " " + site])),
      "storage single video", "storage single LRCLIB", "storage single NetEase",
      ...["video", "LRCLIB", "NetEase"].flatMap((site) => ["reopen single " + site, "interrupt completed " + site])]) {
    const offline = /^(offline|disconnected) /.test(scenario);
    const matchingFirst = /^(first|disconnected) /.test(scenario);
    const interrupt = scenario.startsWith("interrupt ");
    const reopen = interrupt || scenario.startsWith("reopen ");
    const storageFirst = reopen || scenario.includes("storage ");
    const stage = scenario.replace(/^(reopen |interrupt |offline |storage |(?:first|disconnected) (?:clock|storage) )/, "");
    await t.test("a late duration reselects the recording during " + scenario, async (trial) => {
      await clearPlayer();
      network.onLine = true;
      const single = /^(single|duplicate|unrelated|unlabelled) /.test(stage);
      const completed = single || matchingFirst || stage.startsWith("completed");
      const title = "Africa " + scenario;
      const tagged = stage === "bare title" ? title + " (Remastered)" : title;
      const player = { title: tagged, artist: "Toto", tabId: 1, at: 1, playing: true };
      const current = { ...player, durationMs: 295000, positionMs: 12000 };
      trial.mock.method(chrome.tabs, "sendMessage", async () => current);
      const recordings = [340, 295];
      const ids = ["LongerTake0", "WantedTake0"];
      const lengths = ["5:40", "4:55"];
      const requests: URL[] = [];
      const superseded: AbortSignal[] = [];
      let release = () => {};
      const held = new Promise<void>((resolve) => { release = resolve; });
      let waiting = false;
      const hold = async () => { waiting = true; await held; };
      trial.mock.method(globalThis, "fetch", async (url: string, init: RequestInit) => {
        const target = new URL(url);
        requests.push(target);
        if (target.hostname === "lrclib.net") {
          if (interrupt && requests.length > 1) await hold();
          if (stage === "single LRCLIB") return Response.json([
            { trackName: title, artistName: "Toto", syncedLyrics: "[00:15.00]Take 295" },
            { trackName: title, artistName: "Toto", duration: 295, plainLyrics: "Only plain words" },
          ]);
          if (stage === "completed LRCLIB" || stage === "LRCLIB") return Response.json((matchingFirst ? [295, 340] : recordings).map((duration, i) => ({
            trackName: title, artistName: "Toto", duration: i === 0 ? undefined : duration,
            syncedLyrics: (duration === 340 ? "[00:10.00]" : "[00:15.00]") + "Take " + duration,
          })));
          if (stage !== "bare title") return Response.json([{ trackName: title, artistName: "Toto", plainLyrics: "Fallback" }]);
          if (target.searchParams.get("track_name") !== title) return Response.json([]);
          await hold();
          return Response.json(recordings.map((duration) => ({
            trackName: title, artistName: "Toto", duration, syncedLyrics: `[00:10.00]Take ${duration}`,
          })));
        }
        if (target.hostname === "music.youtube.com") {
          if (stage.endsWith("NetEase") || stage === "bare title") return Response.json({});
          const body = JSON.parse(String(init.body));
          if (target.pathname.endsWith("/search")) {
            if (stage === "search") await hold();
            const results = ids.map((videoId, i) => ({
              musicResponsiveListItemRenderer: {
                playlistItemData: { videoId },
                flexColumns: [title, (stage === "unrelated video" && i === 0 ? "Other" : "Toto") + " • Toto IV • " + lengths[i]].map((text) => ({
                  musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text }] } },
                })),
              },
            }));
            if (matchingFirst) return Response.json({ contents: results.reverse() });
            if (stage === "single video") return Response.json({ contents: results.slice(1) });
            if (stage === "duplicate video") return Response.json({ contents: [results[1], results[1]] });
            return Response.json({ contents: results });
          }
          if (target.pathname.endsWith("/next")) {
            if (single && requests.filter((r) => r.pathname.endsWith("/next")).length > 1) return new Response(null, { status: 503 });
            const index = ids.indexOf(body.videoId);
            if (scenario === "video" && index === 0) {
              assert.ok(init.signal);
              superseded.push(init.signal);
              await hold();
            }
            return new Response(fixture("ytm-next-lyrics.json").replaceAll("FTQbiNvZqaY", body.videoId)
              .replaceAll("4:32", completed ? "" : String(lengths[index])).replaceAll("MPLYt_OmZ6OuUbt2B", "MPLY" + recordings[index]));
          }
          if (stage === "words" && body.browseId === "MPLY340") await hold();
          return Response.json({ timedLyricsData: [
            { lyricLine: "Take " + body.browseId.slice(4), cueRange: { startTimeMilliseconds: completed && body.browseId === "MPLY295" ? "15000" : "10000" } },
          ] });
        }
        if (target.pathname.endsWith("/api/search/get")) {
          if (stage === "single video") return Response.json({ result: { songs: [
            { id: "wrong", name: title, artists: [{ name: "Toto" }], duration: 295000 },
          ] } });
          if (stage.endsWith("NetEase") && single) {
            const only = { name: title, artists: [{ name: "Toto" }], id: "295", duration: 0 };
            const second = stage === "duplicate NetEase" ? { ...only, duration: 295000 } : { ...only, id: "other" };
            return Response.json({ result: { songs: stage === "single NetEase" ? [only] : [only, second] } });
          }
          return Response.json({ result: { songs: stage.endsWith("NetEase") ? (matchingFirst ? [295, 340] : recordings).map((duration, i) => ({
            id: String(duration), name: title, artists: [{ name: "Toto" }], duration: completed && i === 0 ? 0 : duration * 1000,
          })) : [] } });
        }
        if (target.pathname.endsWith("/song/lyric")) {
          const id = target.searchParams.get("id");
          if (!completed && id === "340") await hold();
          return Response.json({ lrc: { lyric: (completed && id === "295" ? "[00:15.00]Take " : "[00:10.00]Take ") + id } });
        }
        if (target.hostname === "solr.sscdn.co") return new Response('letras({"response":{"docs":[]}})');
        return Response.json({ response: { sections: [] } });
      });
      session["tab:1"] = player;
      changed();
      await settle();
      if (completed) {
        assert.equal(words.children[0]?.textContent, single || matchingFirst ? "Take 295" : "Take 340");
        network.onLine = !offline;
        const before = requests.length;
        const writes = stateWrites.mock.callCount();
        if (reopen) await clearPlayer();
        if (storageFirst) {
          session["tab:1"] = { ...player, lengthMs: current.durationMs };
          changed();
          await settle();
          assert.deepEqual(JSON.parse(words.dataset["recording"] ?? "{}"), session["tab:1"]);
        }
        if (interrupt) {
          assert.equal(waiting, true);
          network.onLine = false;
          window.dispatchEvent(new Event("offline"));
          current.positionMs = 162000;
        }
        await tick();
        if (interrupt) {
          assert.equal(words.children[0]?.scrolls, 0, "the wrong recording must never scroll, even on the first offline tick");
          assert.equal(words.dataset["playback"], undefined);
          network.onLine = true;
        }
        if (single && !storageFirst) assert.equal(stateWrites.mock.callCount(), writes, "the matching clock needs no redraw");
        assert.equal(words.children[0]?.classes.has("now"), false, "the live clock must not confirm the first take");
        if (single || matchingFirst) assert.equal(requests.length, before, "the preferred recording needs no second search");
        if (offline && !matchingFirst) {
          assert.equal(words.children[0]?.textContent, "Take 340", "the words are still readable");
          assert.equal(words.dataset["playback"], undefined);
          assert.equal(requests.length, before);
          network.onLine = true;
          window.dispatchEvent(new Event("online"));
          await settle();
        }
        current.positionMs = 16000;
      } else assert.equal(waiting, true);
      session["tab:1"] = { ...player, lengthMs: current.durationMs };
      changed();
      await settle();
      const cancelled = superseded[0]?.aborted;
      release();
      await settle();
      await tick();
      const first = words.children[0]?.textContent;
      const lit = words.children[0]?.classes.has("now");
      const count = requests.length;
      await clearPlayer();
      session["tab:1"] = { ...player, lengthMs: current.durationMs };
      changed();
      await settle();
      await tick();
      assert.equal(first, "Take 295");
      assert.equal(lit, true);
      assert.equal(words.children[0]?.textContent, "Take 295");
      assert.equal(words.children[0]?.classes.has("now"), true);
      assert.equal(requests.length, count);
      if (scenario === "video") assert.equal(cancelled, true, "the replacement completed while the old video request was pending");
      if (stage.startsWith("completed")) {
        await clearPlayer();
        network.onLine = false;
        session["tab:1"] = player;
        changed();
        await settle();
        assert.equal(words.children.length, 0, "an offline reopen must not retrieve the discarded 340-second copy");
        assert.equal(requests.length, count);
      }
      if (completed) return;
      assert.equal(requests.filter((url) => url.hostname === "lrclib.net").length, stage === "bare title" ? 2 : 1);
      assert.equal(requests.filter((url) => url.pathname === "/youtubei/v1/search").length, 1);
      if (stage === "search") assert.equal(requests.filter((url) => url.pathname === "/youtubei/v1/next").length, 1);
      if (stage === "video") assert.equal(requests.filter((url) => url.pathname === "/youtubei/v1/browse").length, 1);
    });
  }

  for (const from of ["another tab", "a shorter preview"]) {
    await t.test("one unlabelled result still needs checking when borrowed from " + from, async () => {
      await clearPlayer();
      network.onLine = true;
      reportDuration = false;
      position.videoId = "borrowed-single-" + from;
      position.positionMs = 12000;
      position.durationMs = 295000;
      await selectWithoutDuration(position.videoId);
      await clearPlayer();
      if (from === "a shorter preview") {
        pending = new Promise<void>((resolve) => { replyWithLyrics = resolve; });
        await select(2, position.videoId, 30000);
        await clearPlayer();
        replyWithLyrics();
        await settle();
      }
      const before = requests;
      await selectWithoutDuration(position.videoId, from === "another tab" ? 2 : 1);
      await tick();
      await tick();
      reportDuration = true;
      assert.equal(requests, before + 1);
      assert.equal(words.children[0]?.classes.has("now"), true);
    });
  }

  await t.test("the cache keeps the last 30 recordings and drops older answers", async () => {
    network.onLine = true;
    position.videoId = "cache";
    const before = requests;
    for (let id = 1; id <= 30; id++) await select(1, "cache-" + id);
    assert.equal(requests, before + 30);
    // Learning the last recording's duration reuses its timing. It must
    // not request it again or evict a second song for the same recording.
    reportDuration = false;
    await selectWithoutDuration("cache-31");
    await select(1, "cache-31");
    reportDuration = true;
    assert.equal(requests, before + 31);
    await select(1, "cache-2");
    assert.equal(requests, before + 31);
    await select(1, "cache-1");
    assert.equal(requests, before + 32);
  });

  await t.test("the panel retries offline translations and restores repeated, skipped and unchanged lines", async () => {
    translated = true;
    const current: { title: string; artist: string; lengthMs?: number } = { title: "Song", artist: "Band" };
    session["tab:1"] = current;
    changed();
    await settle();
    turnOnTranslation();
    await t.waitFor(() => assert.equal(problem.textContent, "lyricsOffline"));
    assert.deepEqual(words.children.map((line) => line.children.length), [0, 0, 0, 0, 0]);
    // A session update for this song must keep the pending translation.
    changed();
    await settle();
    assert.equal(problem.textContent, "lyricsOffline");
    network.onLine = true;
    window.dispatchEvent(new Event("online"));
    await t.waitFor(() => assert.equal(words.children[0]?.children.length, 1));
    const unique = ["Baila conmigo", "Madrid", "Otra vez"];
    assert.deepEqual(sent, [unique, unique]);
    assert.deepEqual(words.children.map((line) => line.children.map((layer) => layer.textContent)), [
      ["Dance with me"], [], [], ["Again"], ["Dance with me"],
    ]);
    network.onLine = false;
    current.lengthMs = 295000;
    changed();
    await settle();
    assert.deepEqual(words.children.map((line) => line.textContent), lines);
    assert.deepEqual(words.children.map((line) => line.children.map((layer) => layer.textContent)), [
      ["Dance with me"], [], [], ["Again"], ["Dance with me"],
    ], "matching duration keeps the visible translations offline");
  });

  await t.test("an older exact match cannot erase identical translated lines on replay", async () => {
    network.onLine = true;
    const videoId = "translated";
    await select(1, videoId, 295000);
    await t.waitFor(() => assert.equal(words.children[0]?.children[0]?.textContent, "Dance with me"));
    await clearPlayer();
    session["tab:1"] = { title: "Song", artist: "Band", videoId, tabId: 1, at: 1, playing: true };
    changed();
    await settle();
    await t.waitFor(() => assert.equal(words.children[0]?.children[0]?.textContent, "Dance with me"));
    network.onLine = false;
    await select(1, videoId, 295000);
    assert.equal(words.children[0]?.children[0]?.textContent, "Dance with me");
    assert.equal(words.children[3]?.children[0]?.textContent, "Again");
  });
});
