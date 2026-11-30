// The lyrics panel on the real music sites: opens one song's page on each, starts it the way a visitor
// can, and prints what the panel shows: the song it named, the words, and whether they follow the music.
// Needs the network. Logged out unless PROFILE is a browser profile you signed in with yourself.
//   npm run try:sites [site ...]
// CHROME points at the browser. Google Chrome plays what needs Widevine (Spotify, Apple Music, Amazon Music,
// TIDAL), which Playwright's Chromium can't; the extension is loaded through DevTools, as Chrome ignores
// --load-extension. The sound is muted. SHOTS names a folder for a screenshot of each site as it was left.

import { chromium } from "playwright";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const extension = join(dirname(fileURLToPath(import.meta.url)), "..", "dist", "chrome");
/** How long each site's song is watched once it's started, a sample a second. */
const WATCH_S = 25;

/** Clicks the first of [selectors] that shows, and says which; null when none did. */
async function clickFirst(page, selectors, timeout = 15_000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    for (const selector of selectors) {
      const found = page.locator(selector).first();
      if (await found.isVisible().catch(() => false)) {
        await found.click({ timeout: 5_000 }).catch(() => {});
        return selector;
      }
    }
    await page.waitForTimeout(500);
  }
  return null;
}

/** "Africa" by Toto on each site, 4:55, and how a visitor starts it there. */
const SITES = {
  spotify: { url: "https://open.spotify.com/track/2374M0fQpWi3dLnB54qaLX", play: ['main [data-testid="action-bar-row"] [data-testid="play-button"]', '[data-testid="play-button"]'] },
  // The song's own page: the album's, with the song picked, previews the album's first song.
  applemusic: { url: "https://music.apple.com/us/song/africa/185717604", play: ['button[data-testid="click-action"]:has-text("Preview")', 'button:has-text("Preview")'] },
  deezer: { url: "https://www.deezer.com/track/1079668", consent: ['[data-testid="gdpr-btn-accept-all"]'], play: ['[data-testid="play_button_play"]'] },
  soundcloud: { url: "https://soundcloud.com/toto-official/africa-7", consent: ["#onetrust-accept-btn-handler"], play: ['.fullHero__title .sc-button-play', 'button:has-text("Play current")', ".playButton"] },
  amazonmusic: { url: "https://music.amazon.com/albums/B00138F0MQ?trackAsin=B00137O9J2", play: ['music-button[icon-name="play"]'] },
  tidal: { url: "https://tidal.com/search?q=Africa%20Toto", play: ['[data-test="play-button"]'] },
  youtubemusic: { url: "https://music.youtube.com/watch?v=FTQbiNvZqaY", play: [] },
  youtube: { url: "https://www.youtube.com/watch?v=FTQbiNvZqaY", consent: ['button:has-text("Accept all")'], play: [] },
};

const names = process.argv.slice(2);
const chosen = names.length === 0 ? Object.keys(SITES) : names;
for (const name of chosen) if (!(name in SITES)) throw new Error(`No site "${name}": ${Object.keys(SITES).join(", ")}`);

const profile = process.env.PROFILE ?? (await mkdtemp(join(tmpdir(), "crosstune-sites-")));
const context = await chromium.launchPersistentContext(profile, {
  ...(process.env.CHROME ? { executablePath: process.env.CHROME } : { channel: "chromium" }),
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
      await page.goto(site.url, { waitUntil: "domcontentloaded", timeout: 45_000 });
      await page.waitForTimeout(5_000);
      row.landed = page.url();
      if (site.consent !== undefined) await clickFirst(page, site.consent, 5_000);
      row.started = site.play.length === 0 ? "plays by itself" : ((await clickFirst(page, site.play)) ?? "no play button");
      for (let second = 0; second < WATCH_S; second++) {
        await page.waitForTimeout(1_000);
        const seen = await panel.evaluate(async () => {
          const kept = Object.values(await chrome.storage.session.get(null)).filter((value) => typeof value === "object" && value !== null && "tabId" in value);
          const song = kept.sort((a, b) => b.at - a.at)[0];
          const position = song === undefined ? null : await chrome.tabs.sendMessage(song.tabId, { type: "crosstune-position" }).catch(() => null);
          const words = document.getElementById("words");
          return {
            named: song === undefined ? "" : `${song.title} / ${song.artist}${song.lengthMs === undefined ? "" : ` (${Math.round(song.lengthMs / 1000)} s)`}`,
            message: document.getElementById("message").hidden ? "" : document.getElementById("message").textContent,
            lines: words.hidden ? 0 : words.querySelectorAll("p:not(.gap)").length,
            following: words.classList.contains("following"),
            lit: words.querySelector("p.now")?.textContent ?? "",
            position: position === null ? "" : `${(position.positionMs / 1000).toFixed(1)}/${position.durationMs === undefined ? "?" : (position.durationMs / 1000).toFixed(0)} s ${position.playing ? "playing" : "paused"}`,
          };
        });
        row.named = seen.named || row.named;
        row.lines = Math.max(row.lines, seen.lines);
        row.message = seen.message;
        row.following ||= seen.following;
        if (seen.lit !== "" && row.lit.at(-1)?.text !== seen.lit) row.lit.push({ at: seen.position, text: seen.lit });
        row.position = seen.position || row.position;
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
console.log("\n| Site | Landed on | Started | Song named | Lyrics shown | Lines in time | Last position |");
console.log("| --- | --- | --- | --- | --- | --- | --- |");
for (const row of rows) {
  const lyrics = row.lines > 0 ? `${row.lines} lines` : row.message || "no";
  const timed = row.following ? `yes, ${row.lit.length} lines lit in turn` : "no";
  console.log(`| ${row.site} | ${new URL(row.landed || "about:blank").hostname || row.error} | ${row.started} | ${row.named || "no"} | ${lyrics} | ${timed} | ${row.position || "none"} |`);
}
