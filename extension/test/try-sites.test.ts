import assert from "node:assert/strict";
import { test } from "node:test";
import { chromium } from "playwright";
import { POSITION_MESSAGE, tabKey } from "../src/song.ts";

// Exercise the real command and its page callbacks with a restored player and a new tab.
// No browser or account is needed. The browser test covers the content script itself.
for (const headed of [false, true]) test(`the site report credits only the selected tab as two lines advance (headed: ${headed})`, async (t) => {
  const output: string[] = [];
  const visited: string[] = [];
  const clicked: string[] = [];
  let site = "";
  let second = 0;
  let attempts = 0;
  let focused = false;
  let reloads = 0;
  let now = 0;
  let permissionTimeout = 0;
  const tabId = 9;
  const song = { tabId, at: 1, title: "Africa", artist: "Toto", playing: true };
  const shown = () => {
    if (site.includes("tidal") && second === 40) return { ...song, artist: "Cover" };
    if (site.includes("deezer") && second === 40) return { ...song, title: "Rosanna" };
    return song;
  };
  const stale = { ...song, tabId: 8 };
  const words = {
    get hidden() { return second === 4; },
    classList: { contains: (key: string) => key === "following" && second !== 5 },
    querySelectorAll: (selector: string) => selector === "p:not(.gap)" ? ["One", "Two"] : [],
    querySelector: (selector: string) => selector !== "p.now" || second === 6 ? null : second === 3 ? { firstChild: null, textContent: "" } : {
      firstChild: { textContent: second < 9 ? "One" : "Two" },
      textContent: second === 8 ? "OneUno" : second < 9 ? "One" : "Two",
    },
  };
  Object.assign(globalThis, {
    document: { getElementById: (key: string) => {
      if (key === "words") return words;
      if (key === "message") return { hidden: true, textContent: "old" };
      return { textContent: key === "title" ? shown().title : key === "artist" ? shown().artist : "" };
    } },
    chrome: {
      permissions: { contains: async ({ origins }: { origins: string[] }) => {
        assert.deepEqual(origins, ["https://music.amazon.com/*"]);
        return headed;
      } },
      tabs: {
        getCurrent: async () => ({ id: tabId }),
        sendMessage: async (id: number, message: { type: string }) => {
          assert.equal(id, tabId);
          assert.equal(message.type, POSITION_MESSAGE);
          if (site.includes("deezer")) return { positionMs: 3000, playing: false };
          if (second <= 2 || site.includes("tidal") || (headed && second === 40)) throw new Error("no listener yet");
          return { positionMs: 1000 * second, durationMs: 295000, playing: true };
        },
      },
      storage: {
        local: { set: async () => {} },
        session: { get: async () => site.includes("amazon") ? {
          [tabKey(tabId)]: { ...song, lengthMs: second < 9 ? 30000 : 295000 },
        } : site.includes("music.youtube") ? {
          [tabKey(tabId)]: { ...song, videoId: second < 9 ? "first" : "second", lengthMs: 295000 },
        } : site.includes("youtube") ? { [tabKey(8)]: stale } : {
          [tabKey(tabId)]: second < 9 || (headed && second === 40) || (second === 40 && !site.includes("apple")) ? shown() : { ...song, lengthMs: 295000 },
        } },
      },
    },
  });
  const page = {
    goto: async (url: string) => { visited.push(url); site = url; second = 0; focused = false; },
    url: () => site,
    bringToFront: async () => { focused = true; },
    reload: async () => { assert.ok(focused); reloads++; },
    waitForFunction: async (fn: (origin: string) => Promise<boolean>, origin: string, options: { timeout: number }) => {
      permissionTimeout = options.timeout;
      if (!(await fn(origin))) throw new Error("missing permission");
    },
    waitForTimeout: async (ms: number) => { now += ms; if (ms === 1000) second++; },
    evaluate: (fn: (arg: unknown) => unknown, arg: unknown) => fn(arg),
    locator: (selector: string) => ({
      filter: ({ visible }: { visible: boolean }) => ({ first: () => ({
        isVisible: async () => visible && selector.includes("Play") && ++attempts > 1,
        click: async ({ timeout }: { timeout: number }) => { assert.equal(timeout, 2_000); clicked.push(selector); },
      }) }),
    }),
    close: async () => {},
  };
  let headless;
  let muted = false;
  t.mock.method(chromium, "launchPersistentContext", async (_profile: string, options: { headless: boolean; args: string[] }) => {
    headless = options.headless;
    muted = options.args.includes("--mute-audio");
    return {
      browser: () => ({ newBrowserCDPSession: async () => ({ send: async () => ({ id: "test" }) }) }),
      newPage: async () => page, close: async () => {},
    };
  });
  t.mock.method(Date, "now", () => now);
  t.mock.method(console, "log", (line: string) => output.push(line));
  const args = process.argv;
  const env = process.env;
  process.env = { ...env, HEADED: headed ? "1" : "0" };
  process.argv = ["node", "try-sites.mjs", "applemusic", "youtube", "deezer", "tidal", "youtubemusic", "amazonmusic"];
  t.after(() => { process.argv = args; process.env = env; });
  await import(new URL(`../scripts/try-sites.mjs?headed=${headed}`, import.meta.url).href);
  assert.equal(headless, !headed);
  assert.equal(permissionTimeout, headed ? 60_000 : 1_000);
  assert.ok(muted);
  assert.equal(reloads, headed ? 6 : 5);
  assert.deepEqual(visited, [
    "chrome-extension://test/panel.html",
    "chrome-extension://test/options.html", "https://music.apple.com/us/song/africa/185717604",
    "chrome-extension://test/options.html", "https://www.youtube.com/watch?v=FTQbiNvZqaY",
    "chrome-extension://test/options.html", "https://www.deezer.com/track/1079668",
    "chrome-extension://test/options.html", "https://tidal.com/search?q=Africa%20Toto",
    "chrome-extension://test/options.html", "https://music.youtube.com/watch?v=FTQbiNvZqaY",
    "chrome-extension://test/options.html", ...(headed ? ["https://music.amazon.com/albums/B00138F0MQ?trackAsin=B00137O9J2"] : []),
  ]);
  assert.deepEqual(clicked, ['main button[data-testid="click-action"]:has(:text-is("Play"))']);
  assert.deepEqual(JSON.parse(output[0] ?? ""), {
    site: "applemusic", landed: visited[2], started: clicked[0], named: "Africa / Toto (295 s)",
    lines: 2, following: true, lit: [{ text: "One", at: 7000 }, { text: "Two", at: 9000 }],
    position: headed ? "39.0/295 s playing" : "40.0/295 s playing", message: "",
  });
  assert.deepEqual(JSON.parse(output[1] ?? ""), {
    site: "youtube", landed: visited[4], started: "autoplay requested",
    named: "", lines: 0, following: false, lit: [], position: "",
  });
  assert.deepEqual(JSON.parse(output[2] ?? ""), {
    site: "deezer", landed: visited[6], started: "no play button", named: "Rosanna / Toto",
    lines: 2, following: false, lit: [], position: "3.0/? s paused", message: "",
  });
  assert.deepEqual(JSON.parse(output[3] ?? ""), {
    site: "tidal", landed: visited[8], started: "no play button", named: "Africa / Cover",
    lines: 2, following: false, lit: [], position: "", message: "",
  });
  const video = JSON.parse(output[4] ?? "");
  assert.equal(video.following, false);
  assert.deepEqual(video.lit, [{ text: "Two", at: 9000 }]);
  const amazon = JSON.parse(output[5] ?? "");
  if (headed) {
    assert.equal(amazon.following, false);
    assert.deepEqual(amazon.lit, [{ text: "Two", at: 9000 }]);
  } else assert.equal(amazon.error, "Error: Allow Amazon Music in extension settings with HEADED=1");
  assert.match(output[6] ?? "", /Playback action/);
});
