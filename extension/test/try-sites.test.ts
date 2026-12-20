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
  let permissionChecks = 0;
  const tabId = 9;
  const song = { tabId, at: 1, title: "Africa", artist: "Toto", playing: true };
  const shown = () => {
    if (site.includes("tidal") && second === 40) return { ...song, artist: "Cover" };
    if (site.includes("deezer") && second >= 39) return { ...song, title: "Rosanna" };
    return song;
  };
  const stale = { ...song, tabId: 8 };
  const highlighted = () => {
    // The old line is still on screen when the new recording or tab is first selected.
    if (second === 9 && (site.includes("youtube") || site.includes("amazon") || site.includes("spotify"))) return "One";
    // A brief duration conflict at second 12 also leaves the old line on screen.
    if (site.includes("soundcloud") && (second === 12 || second === 13)) return "One";
    if (site.includes("spotify") && [12, 15, 16, 17, 18, 19, 20, 21].includes(second)) return "Third";
    if (site.includes("music.youtube") && second === 15) return "Previous recording";
    if (site.includes("music.youtube") && second === 14) return "Next video";
    return second < 9 ? "One" : "Two";
  };
  const words = {
    get dataset() {
      const displayedId = site.includes("music.youtube") ? second <= 9 ? "first" : "second" : undefined;
      // The displayed recording, the panel's last highlight and the live poll
      // may each be from a different player while a page is changing tracks.
      const switching = site.includes("spotify");
      const recording = JSON.stringify(switching && second === 16 ? null : {
        ...shown(), videoId: displayedId, tabId: switching && second === 15 ? 8 : tabId,
        lengthMs: switching && second === 17 ? 30000 : undefined,
      });
      if (second <= 2 || (site.includes("tidal") && second < 40)) return { recording };
      // A different tab can take over at 17 s and close between the 11 and 12 s samples.
      const other = site.includes("spotify") && (second === 9 || second === 12);
      const videoId = site.includes("music.youtube") && second === 15 ? "first" : displayedId;
      const preview = ((site.includes("amazon") || site.includes("soundcloud")) && second <= 9) ||
        (site.includes("soundcloud") && second === 13);
      return { recording, playback: JSON.stringify({
        title: switching && second === 18 ? "Other" : shown().title,
        artist: switching && second === 19 ? "Other" : site.includes("tidal") ? song.artist : shown().artist,
        tabId: other ? 8 : tabId, videoId, positionMs: other ? 17000 : 1000 * second - 25,
        durationMs: site.includes("deezer") || (site.includes("soundcloud") && headed && second < 9) ? undefined : preview ? 30000 : 295000, playing: !site.includes("deezer"),
      }) };
    },
    get hidden() { return second === 4 || (site.includes("tidal") && second === 40) || (site.includes("music.youtube") && !headed && second >= 10); },
    classList: { contains: (key: string) => key === "following" && second !== 5 },
    querySelectorAll: (selector: string) => selector === "p:not(.gap)" ? ["One", "Two"] : [],
    querySelector: (selector: string) => selector !== "p.now" || second === 6 ? null : second === 3 ? { firstChild: null, textContent: "" } : {
      firstChild: { textContent: highlighted() },
      textContent: second === 8 ? "OneUno" : second < 9 ? "One" : "Two",
    },
  };
  Object.assign(globalThis, {
    document: { getElementById: (key: string) => {
      if (key === "words") return words;
      if (key === "message" && site.includes("music.youtube") && !headed && second >= 10) {
        return { hidden: false, textContent: "No lyrics for this song" };
      }
      if (key === "message") return { hidden: true, textContent: "old" };
      return { textContent: key === "title" ? shown().title : key === "artist" ? shown().artist : "" };
    } },
    chrome: {
      permissions: { contains: async ({ origins }: { origins: string[] }) => {
        assert.deepEqual(origins, ["https://music.amazon.com/*"]);
        permissionChecks++;
        assert.ok(permissionChecks <= (headed ? 241 : 5), "the permission wait must stop at the deadline");
        return headed && permissionChecks === 241;
      } },
      tabs: {
        getCurrent: async () => ({ id: tabId }),
        sendMessage: async (id: number, message: { type: string }) => {
          assert.equal(id, tabId);
          assert.equal(message.type, POSITION_MESSAGE);
          if (site.includes("deezer")) return { ...shown(), positionMs: 3000, playing: false };
          if (!headed && site.includes("soundcloud") && second < 9) return null;
          if (second <= 2 || site.includes("tidal") || (headed && second === 40)) throw new Error("no listener yet");
          const preview = (site.includes("amazon") && second < 9) || (site.includes("soundcloud") && (second < 9 || second === 12));
          const videoId = site.includes("music.youtube") ? second < 9 ? "first" : second === 14 ? "next" : "second" : undefined;
          return { videoId,
            title: site.includes("spotify") && second === 20 ? "Another" : shown().title,
            artist: site.includes("spotify") && second === 21 ? "Different" : shown().artist,
            positionMs: 1000 * second, durationMs: preview ? 30000 : 295000, playing: true };
        },
      },
      storage: {
        local: { set: async () => {} },
        session: { get: async () => site.includes("amazon") ? {
          [tabKey(tabId)]: { ...song, lengthMs: second < 9 ? 30000 : 295000 },
        } : site.includes("spotify") ? {
          [tabKey(8)]: second <= 8 ? stale : { ...stale, playing: false },
          [tabKey(tabId)]: { ...song, at: 0 },
        } : site.includes("soundcloud") ? {
          [tabKey(tabId)]: second < 8 ? song : { ...song, lengthMs: 295000 },
        } : site.includes("music.youtube") ? {
          [tabKey(tabId)]: { ...song, videoId: second < 9 ? "first" : "second", lengthMs: 295000 },
        } : site.includes("youtube") ? { [tabKey(8)]: stale } : site.includes("apple") && second === 40 && !headed ? {
          [tabKey(tabId)]: { ...song, lengthMs: 295001 },
        } : {
          [tabKey(tabId)]: second < 9 || (headed && second === 40) || (second >= 39 && !site.includes("apple")) ? shown() : { ...song, lengthMs: 295000 },
        } },
      },
    },
  });
  const page = {
    goto: async (url: string) => { visited.push(url); site = url; second = 0; focused = false; },
    url: () => site,
    bringToFront: async () => { focused = true; },
    reload: async () => { assert.ok(focused); reloads++; },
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
  process.argv = ["node", "try-sites.mjs", "applemusic", "youtube", "deezer", "tidal", "youtubemusic", "amazonmusic", "spotify", "soundcloud"];
  t.after(() => { process.argv = args; process.env = env; });
  await import(new URL(`../scripts/try-sites.mjs?headed=${headed}`, import.meta.url).href);
  assert.equal(headless, !headed);
  assert.equal(permissionChecks, headed ? 241 : 5);
  assert.ok(muted);
  const restored = JSON.parse(output[6] ?? "");
  assert.deepEqual(restored.lit, [{ text: "Two", at: 9975 }]);
  assert.equal(restored.following, false);
  assert.equal(restored.error, undefined, "an empty panel during a switch must not end the run");
  const video = JSON.parse(output[4] ?? "");
  assert.equal(video.following, false);
  if (headed) assert.deepEqual(video.lit, [{ text: "Two", at: 9975 }]);
  else {
    assert.equal(video.lines, 0, "the previous video's words cannot count for a video without lyrics");
    assert.equal(video.message, "No lyrics for this song");
    assert.deepEqual(video.lit, []);
  }
  const late = JSON.parse(output[7] ?? "");
  assert.deepEqual(late.lit, [{ text: "Two", at: 9975 }]);
  assert.equal(late.following, false);
  assert.equal(reloads, 0);
  assert.deepEqual(visited, [
    "chrome-extension://test/panel.html",
    "chrome-extension://test/options.html", "https://music.apple.com/us/song/africa/185717604",
    "chrome-extension://test/options.html", "https://www.youtube.com/watch?v=FTQbiNvZqaY",
    "chrome-extension://test/options.html", "https://www.deezer.com/track/1079668",
    "chrome-extension://test/options.html", "https://tidal.com/search?q=Africa%20Toto",
    "chrome-extension://test/options.html", "https://music.youtube.com/watch?v=FTQbiNvZqaY",
    "chrome-extension://test/options.html", ...(headed ? ["https://music.amazon.com/albums/B00138F0MQ?trackAsin=B00137O9J2"] : []),
    "chrome-extension://test/options.html", "https://open.spotify.com/track/2374M0fQpWi3dLnB54qaLX",
    "chrome-extension://test/options.html", "https://soundcloud.com/toto-official/africa-7",
  ]);
  assert.deepEqual(clicked, [
    'main button[data-testid="click-action"]:has(:text-is("Play"))',
    ...(headed ? ['music-text-row:has([role="button"][aria-label="Africa"]) button[aria-label="Play"]'] : []),
    'button:has-text("Play current")',
  ]);
  assert.deepEqual(JSON.parse(output[0] ?? ""), {
    site: "applemusic", landed: visited[2], started: clicked[0], named: "Africa / Toto (295 s)",
    lines: 2, following: true, lit: [{ text: "One", at: 6975 }, { text: "Two", at: 8975 }],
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
    lines: 0, following: false, lit: [], position: "", message: "",
  });
  const amazon = JSON.parse(output[5] ?? "");
  if (headed) {
    assert.equal(amazon.following, false);
    assert.deepEqual(amazon.lit, [{ text: "Two", at: 9975 }]);
  } else assert.equal(amazon.error, "Error: Allow Amazon Music in extension settings with HEADED=1");
  assert.match(output[8] ?? "", /Playback action/);
});
