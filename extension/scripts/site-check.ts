import type { Page } from "playwright";
import { AMAZON_MATCH } from "../src/hosts.ts";
import { type PlayerPosition, type TabSong, currentSong, songsIn } from "../src/song.ts";

/** "Africa" by Toto on each site, and how a visitor starts it there. */
export const SITES: Record<string, { url: string; consent?: string[]; play: string[] }> = {
  spotify: { url: "https://open.spotify.com/track/2374M0fQpWi3dLnB54qaLX", play: ['main [data-testid="action-bar-row"] [data-testid="play-button"]', '[data-testid="play-button"]'] },
  // The song's own page: the album's, with the song picked, previews the album's first song.
  applemusic: { url: "https://music.apple.com/us/song/africa/185717604", play: ['main button[data-testid="click-action"]:has(:text-is("Play"))', 'main button[data-testid="click-action"]:has(:text-is("Preview"))'] },
  deezer: { url: "https://www.deezer.com/track/1079668", consent: ['[data-testid="gdpr-btn-refuse-all"]'], play: ['[data-testid="play_button_play"]'] },
  soundcloud: { url: "https://soundcloud.com/toto-official/africa-7", consent: ["#onetrust-reject-all-handler"], play: ['.fullHero__title .sc-button-play', 'button:has-text("Play current")', ".playButton"] },
  // One album layout puts the row's accessible label behind the controls.
  // Use the Play button inside that track, never the album's first Play button.
  amazonmusic: { url: "https://music.amazon.com/albums/B00138F0MQ?trackAsin=B00137O9J2", play: [
    'button[aria-label="Africa"]',
    'music-text-row:has([role="button"][aria-label="Africa"]) button[aria-label="Play"]',
    '[role="button"][aria-label="Africa"]',
  ] },
  tidal: { url: "https://tidal.com/search?q=Africa%20Toto", play: ['[data-test="play-button"]'] },
  youtubemusic: { url: "https://music.youtube.com/watch?v=FTQbiNvZqaY", play: [] },
  youtube: { url: "https://www.youtube.com/watch?v=FTQbiNvZqaY", consent: ['button:has-text("Reject all")'], play: [] },
};

export function sitesToTry(names: string[]): string[] {
  const chosen = names.length === 0 ? Object.keys(SITES) : names;
  for (const name of chosen) {
    if (!Object.hasOwn(SITES, name)) throw new Error(`No site "${name}": ${Object.keys(SITES).join(", ")}`);
  }
  return chosen;
}

/** Headed runs give the tester time to allow just this player in Settings. */
export async function waitForAmazon(page: Page, headed: boolean): Promise<void> {
  // Playwright 1.66 accepts a pending promise as a truthy waitForFunction predicate.
  // Await the browser's answer before deciding whether the settings page can close.
  const deadline = Date.now() + (headed ? 60_000 : 1_000);
  while (!(await page.evaluate((origin) => chrome.permissions.contains({ origins: [origin] }), AMAZON_MATCH))) {
    if (Date.now() >= deadline) throw new Error("Allow Amazon Music in extension settings with HEADED=1");
    await page.waitForTimeout(250);
  }
}

export async function clickAvailable(selectors: string[], click: (selector: string) => Promise<boolean>): Promise<string | null> {
  for (const selector of selectors) {
    if (await click(selector).catch(() => false)) return selector;
  }
  return null;
}

export function songOnTab(kept: Record<string, unknown>, tabId: number, shown: Pick<TabSong, "title" | "artist">): TabSong | null {
  const song = currentSong(songsIn(kept));
  return song?.tabId === tabId && song.title === shown.title && song.artist === shown.artist ? song : null;
}

export interface Highlight {
  text: string;
  at: number;
}

export function noteLine(lit: Highlight[], text: string, position: Pick<PlayerPosition, "positionMs" | "playing"> | null): void {
  const last = lit.at(-1);
  if (!position?.playing || text === "" || last?.text === text) return;
  if (last === undefined || position.positionMs > last.at) lit.push({ text, at: position.positionMs });
}
