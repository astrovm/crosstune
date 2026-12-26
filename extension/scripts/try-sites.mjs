// The lyrics panel on the real music sites: opens one song's page on each, starts it the way a visitor
// can, and prints what the panel shows: the song it named, the words, and whether they follow the music.
// Needs the network. Logged out unless PROFILE is a browser profile you signed in with yourself.
//   npm run try:sites [site ...]
// CHROME points at the browser. Google Chrome plays what needs Widevine (Spotify, Apple Music, Amazon Music,
// TIDAL), which Playwright's Chromium can't; the extension is loaded through DevTools, as Chrome ignores
// --load-extension. The sound is muted. SHOTS names a folder for a screenshot of each site as it was left.

import { SITES, waitForAmazon, clickAvailable, noteLine, sitesToTry, songOnTab } from "./site-check.ts";
import { fitsLength } from "../src/panelview.ts";
import { POSITION_MESSAGE, sameRecording } from "../src/song.ts";
import { chromium } from "playwright";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const extension = join(dirname(fileURLToPath(import.meta.url)), "..", "dist", "chrome");
/** How long each site's song is watched once it's started, a sample a second. */
// The first two sung lines can start more than 25 seconds into the recording.
const WATCH_S = 40;

/** Clicks the first of [selectors] that shows, and says which; null when none did. */
async function clickFirst(page, selectors, timeout = 15_000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    const clicked = await clickAvailable(selectors, async (selector) => {
      const found = page.locator(selector).filter({ visible: true }).first();
      if (!(await found.isVisible())) return false;
      await found.click({ timeout: 2_000 });
      return true;
    });
    if (clicked !== null) return clicked;
    await page.waitForTimeout(500);
  }
  return null;
}

const chosen = sitesToTry(process.argv.slice(2));

const profile = process.env.PROFILE ?? (await mkdtemp(join(tmpdir(), "crosstune-sites-")));
const context = await chromium.launchPersistentContext(profile, {
  ...(process.env.CHROME ? { executablePath: process.env.CHROME } : { channel: "chromium" }),
  headless: process.env.HEADED !== "1",
  viewport: { width: 1280, height: 900 },
  ignoreDefaultArgs: ["--disable-extensions", "--disable-component-update"],
  args: ["--mute-audio", "--autoplay-policy=no-user-gesture-required", "--enable-unsafe-extension-debugging"],
});
const rows = [];
try {
  const { id } = await (await context.browser().newBrowserCDPSession()).send("Extensions.loadUnpacked", { path: extension });
  const panel = await context.newPage();
  await panel.goto(`chrome-extension://${id}/panel.html`);
  // The songs' own pages stay where they are, rather than open in the service picked.
  await panel.evaluate(() => chrome.storage.local.set({ enabled: false }));
  for (const name of chosen) {
    const site = SITES[name];
    const page = await context.newPage();
    const row = { site: name, landed: "", started: "", named: "", lines: 0, following: false, lit: [], position: "" };
    rows.push(row);
    try {
      // Get the ID from this tab itself before it leaves the extension. A restored tab can
      // have the very same URL and song, and redirects can change the URL at any time.
      await page.goto(`chrome-extension://${id}/options.html`);
      if (name === "amazonmusic") await waitForAmazon(page, process.env.HEADED === "1");
      const tabId = await page.evaluate(async () => (await chrome.tabs.getCurrent()).id);
      await page.goto(site.url, { waitUntil: "domcontentloaded", timeout: 45_000 });
      await page.waitForTimeout(5_000);
      row.landed = page.url();
      if (site.consent !== undefined) await clickFirst(page, site.consent, 5_000);
      row.started = site.play.length === 0 ? "autoplay requested" : ((await clickFirst(page, site.play)) ?? "no play button");
      // Follow the music with the same panel open throughout, as a listener would.
      await panel.bringToFront();
      let recording;
      for (let second = 0; second < WATCH_S; second++) {
        await page.waitForTimeout(1_000);
        const seen = await panel.evaluate(async ({ tabId, type }) => {
          const position = await chrome.tabs.sendMessage(tabId, { type }).catch(() => null);
          const kept = await chrome.storage.session.get(null);
          const words = document.getElementById("words");
          return {
            kept, position,
            displayed: JSON.parse(words.dataset.recording),
            playback: words.dataset.playback ? JSON.parse(words.dataset.playback) : null,
            title: document.getElementById("title").textContent,
            artist: document.getElementById("artist").textContent,
            message: document.getElementById("message").hidden ? "" : document.getElementById("message").textContent,
            lines: words.hidden ? 0 : words.querySelectorAll("p:not(.gap)").length,
            lit: !words.hidden && words.classList.contains("following") ? words.querySelector("p.now")?.firstChild?.textContent ?? "" : "",
          };
        }, { tabId, type: POSITION_MESSAGE });
        const song = seen.displayed === null ? null : songOnTab(seen.kept, tabId, seen.displayed);
        // The live clock can switch from a preview to the song before session storage catches up.
        const live = seen.position?.durationMs;
        if (song === null || (seen.position && !sameRecording(song, seen.position)) || !fitsLength(song.lengthMs, live)) continue;
        const shown = seen.displayed;
        if (shown?.tabId !== tabId || !sameRecording(song, shown) || !fitsLength(shown.lengthMs, song.lengthMs ?? live)) continue;
        const played = seen.playback;
        const fromPlayer = played?.tabId === tabId && sameRecording(song, played);
        const duration = song.lengthMs ?? live ?? shown.lengthMs ?? (fromPlayer ? played.durationMs : undefined);
        const same = recording && sameRecording(recording, song) && fitsLength(recording.lengthMs, duration);
        if (!same) Object.assign(row, { lines: 0, lit: [], position: "" });
        const length = (same ? recording.lengthMs : undefined) ?? duration;
        recording = { ...song, lengthMs: length };
        // As the panel names it, which can be tidier than the site does.
        row.named = `${seen.title} / ${seen.artist}${length === undefined ? "" : ` (${Math.round(length / 1000)} s)`}`;
        row.lines = Math.max(row.lines, seen.lines);
        row.message = seen.message;
        const position = seen.position;
        // A second tab can take over and close between samples. Only the panel's own
        // position tells us which tab and recording supplied the highlighted line.
        if (fromPlayer && fitsLength(length, played.durationMs)) {
          noteLine(row.lit, seen.lit, played);
        }
        row.following = row.lit.length >= 2;
        if (position) row.position = `${(position.positionMs / 1000).toFixed(1)}/${position.durationMs === undefined ? "?" : (position.durationMs / 1000).toFixed(0)} s ${position.playing ? "playing" : "paused"}`;
      }
    } catch (error) {
      row.error = String(error).split("\n")[0];
    }
    console.log(JSON.stringify(row));
    if (process.env.SHOTS !== undefined) await page.screenshot({ path: join(process.env.SHOTS, `${name}.png`) }).catch(() => {});
    await page.close();
  }
} finally {
  await context.close();
  if (process.env.PROFILE === undefined) await rm(profile, { recursive: true, force: true });
}
console.log("\n| Site | Landed on | Playback action | Song named | Lyrics shown | Lines in time | Last position |");
console.log("| --- | --- | --- | --- | --- | --- | --- |");
for (const row of rows) {
  const lyrics = row.lines > 0 ? `${row.lines} lines` : row.message || "no";
  const timed = row.following ? `yes, ${row.lit.length} lines lit in turn` : "no";
  console.log(`| ${row.site} | ${new URL(row.landed || "about:blank").hostname || row.error} | ${row.started} | ${row.named || "no"} | ${lyrics} | ${timed} | ${row.position || "none"} |`);
}
