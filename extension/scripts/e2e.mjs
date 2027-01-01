// Loads the built Chrome extension into headless Chromium and clicks a Spotify song link on a
// local page; it should end up on that song on YouTube Music. Needs the internet, like the extension.
//   npm run build && node scripts/e2e.mjs
// CHROME points at another Chromium, Brave or Edge, to try it there.

import { chromium } from "playwright";
import { createServer } from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const extension = join(dirname(fileURLToPath(import.meta.url)), "..", "dist", "chrome");
const SPOTIFY_SONG = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT";
// As a person's Chrome says it is: headless Chrome's own says "HeadlessChrome", which Spotify takes
// for a bot and shows what it hides from people's browsers, so the test passed where people's didn't.
const PEOPLES_CHROME = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36";

const server = createServer((_, response) => {
  response.setHeader("content-type", "text/html");
  response.end(`<!doctype html><title>Test page</title><a id="song" href="${SPOTIFY_SONG}">A Spotify song</a>`);
});
await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
const page_url = `http://127.0.0.1:${server.address().port}/`;

const profile = await mkdtemp(join(tmpdir(), "crosstune-e2e-"));
const context = await chromium.launchPersistentContext(profile, {
  ...(process.env.CHROME ? { executablePath: process.env.CHROME } : { channel: "chromium" }),
  args: [`--disable-extensions-except=${extension}`, `--load-extension=${extension}`, `--user-agent=${PEOPLES_CHROME}`],
});
let failed = false;
try {
  const page = await context.newPage();
  await page.goto(page_url);
  console.log(`page:    ${page.url()}`);
  console.log(`click:   ${SPOTIFY_SONG}`);
  await page.click("#song");
  try {
    await page.waitForURL(/^https:\/\/music\.youtube\.com\/watch\?v=/, { timeout: 20_000 });
  } catch {
    failed = true;
  }
  console.log(`landed:  ${page.url()}`);
  if (failed) console.log("FAIL: the tab did not end on a YouTube Music song");
  else console.log("OK: the Spotify song link ended on YouTube Music");
  if (!failed) {
    // The browser stops the extension's worker when it has had nothing to do for a while.
    const browser = await context.newCDPSession(page);
    const { targetInfos } = await browser.send("Target.getTargets");
    for (const { type, targetId } of targetInfos) if (type === "service_worker") await browser.send("Target.closeTarget", { targetId });
    // Back lands on the Spotify link again, and has to stay there instead of being sent away once more.
    await page.goBack({ waitUntil: "commit" });
    await page.waitForTimeout(4_000);
    console.log(`back:    ${page.url()}`);
    if (!page.url().startsWith("https://open.spotify.com/")) {
      failed = true;
      console.log("FAIL: Back did not stay on the Spotify link");
    } else console.log("OK: Back stays on the Spotify link");
  }
} finally {
  await context.close();
  server.close();
  await rm(profile, { recursive: true, force: true });
}
process.exit(failed ? 1 : 0);
