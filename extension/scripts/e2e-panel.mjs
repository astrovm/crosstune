// Every state of the lyrics panel, in Chromium with the built extension: no song, looking, words that
// follow the music, an ad, no lyrics, an instrumental, sites that won't answer, offline, a video that
// isn't music, Korean, Japanese and Chinese lines in the narrowest panel, and the panel closed, in light and dark and in another language. Nothing leaves the
// computer: a page playing silence stands in for the music site and recorded answers for the lyrics
// sites, and a request nobody planned for fails the test. Screenshots land in dist/panel-shots/.
//   npm run build && node scripts/e2e-panel.mjs
// CHROME points at another Chromium, Brave or Edge, to try it there.

import { chromium } from "playwright";
import { SITES, clickAvailable, waitForAmazon } from "./site-check.ts";
import assert from "node:assert/strict";
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const extension = join(root, "dist", "chrome");
const shots = join(root, "dist", "panel-shots");
const fixture = (name) => readFile(join(root, "test", "fixtures", name), "utf8");
const lrclibAfrica = await fixture("lrclib-search.json");

const LENGTH_S = 295;
const FIRST_LINE = "Paper boats along the river";
const SECOND_LINE = "We sang until the morning came";
/** The same song's words in Korean, for the Latin letters and the translation. */
const KOREAN = [["Paper boats along the river", "강물 따라 종이배"], ["We sang until the morning came", "아침이 올 때까지 노래했어"], ["Every window holds a lantern", "창문마다 등불이 있어"], ["And the night forgets its name", "밤은 이름을 잊어"]];
const lrclibKorean = KOREAN.reduce((body, [english, korean]) => body.replaceAll(english, korean), lrclibAfrica.replaceAll('"Africa"', '"Korean Song"'));
/** And in Japanese, for the readings over them, each written as its parts are: 紙:かみ. */
const JAPANESE = [["Paper boats along the river", "川:かわ に 浮:う かぶ 紙:かみ の 舟:ふね"], ["We sang until the morning came", "朝:あさ が 来:く るまで 歌:うた った"], ["Every window holds a lantern", "窓:まど ごとに 明:あ かりがある"], ["And the night forgets its name", "夜:よる は 名前:なまえ を 忘:わす れる"]];
const lrclibJapanese = JAPANESE.reduce((body, [english, japanese]) => body.replaceAll(english, japanese.replaceAll(/:[^ ]+| /g, "")), lrclibAfrica.replaceAll('"Africa"', '"Japanese Song"'));
/** An English song with a Spanish verse, each line long enough for the browser to be sure of its language. */
const MIXED = [["Paper boats along the river", "I will wait for you until the end of time and the river runs dry"], ["We sang until the morning came", "Quiero que bailes conmigo esta noche bajo las estrellas"], ["Every window holds a lantern", "Every single night I dream of you and the summer we spent by the sea"], ["And the night forgets its name", "Cuando la luna se esconde detrás de las montañas del sur"]];
const lrclibMixed = MIXED.reduce((body, [english, mixed]) => body.replaceAll(english, mixed), lrclibAfrica.replaceAll('"Africa"', '"Mixed Song"'));
/** Lines to wrap in the narrowest panel: Korean, which breaks only between words, then Japanese and Chinese, which break between characters but never start a row with 、 or 。, and a Latin word with no spaces, which must still fit. */
const WRAPPING = [
  "강물 따라 종이배야",
  "아침이 올 때까지 노래했어",
  "창문마다 등불이 있어",
  "夜明けまで川沿いを歩いて、紙の舟を流しながら、君の名前を何度も呼んでいた。",
  "我们沿着河边一直唱到天亮，每一扇窗户都挂着一盏灯笼，照亮回家的路。",
  "Supercalifragilisticexpialidociousandthensomemorewithoutanyspacesatall",
];
const lrclibWrapping = JSON.stringify([{ id: 1, name: "Wrapping Song", trackName: "Wrapping Song", artistName: "Toto", albumName: "Toto IV", duration: LENGTH_S, instrumental: false, hasWordSync: false, plainLyrics: WRAPPING.join("\n"), syncedLyrics: WRAPPING.map((line, at) => `[00:${String(10 + at * 5).padStart(2, "0")}.50] ${line}`).join("\n") }]);
const GOOGLE = "https://clients5.google.com/translate_a/t";
const MYMEMORY = "https://api.mymemory.translated.net/get";
/** Google Translate as it answers from a language it found: a row per line, here each line's English. */
const google = (route) => {
  const lines = new URLSearchParams(route.request().postData() ?? "").getAll("q");
  const english = new Map(KOREAN.map(([from, to]) => [to, from]));
  return route.fulfill({ contentType: "application/json", headers: { "access-control-allow-origin": "*" }, body: JSON.stringify(lines.map((line) => [english.get(line) ?? `In English: ${line}`, "ko"])) });
};

/** A music site's page: it plays a silence as long as the song, and says what it plays as they do. */
const musicPage = `<!doctype html><title>Player</title><body><script>
  let audio;
  window.load = (seconds) => {
    const samples = 8000 * seconds;
    const wav = new DataView(new ArrayBuffer(44));
    const text = (at, word) => [...word].forEach((letter, i) => wav.setUint8(at + i, letter.charCodeAt(0)));
    text(0, "RIFF"); wav.setUint32(4, 36 + samples, true); text(8, "WAVEfmt "); wav.setUint32(16, 16, true); wav.setUint16(20, 1, true); wav.setUint16(22, 1, true);
    wav.setUint32(24, 8000, true); wav.setUint32(28, 8000, true); wav.setUint16(32, 1, true); wav.setUint16(34, 8, true); text(36, "data"); wav.setUint32(40, samples, true);
    audio?.remove();
    audio = document.createElement("audio");
    audio.src = URL.createObjectURL(new Blob([wav.buffer, new Uint8Array(samples).fill(128)], { type: "audio/wav" }));
    document.body.append(audio);
  };
  window.unload = () => { audio?.remove(); audio = undefined; };
  window.load(${LENGTH_S});
  window.say = (title, artist, album = "An Album") => { navigator.mediaSession.metadata = new MediaMetadata({ title, artist, album }); };
  window.ad = (showing) => document.body.classList.toggle("ad-showing", showing);
  window.go = (seconds) => { audio.currentTime = seconds; return audio.play(); };
</script>`;

/** SoundCloud's page: no media element, only a progress bar that says its second, as theirs does. */
const soundcloudPage = `<!doctype html><title>Player</title><body>
  <div class="playbackTimeline__progressWrapper" role="progressbar" aria-valuenow="0" aria-valuemax="${LENGTH_S}"></div>
  <script>
    window.say = (title, artist) => { navigator.mediaSession.metadata = new MediaMetadata({ title, artist, album: "" }); };
    // The bar moves to [seconds] and stays, so the only way past it is the time since it moved.
    window.go = (seconds) => {
      document.querySelector(".playbackTimeline__progressWrapper").setAttribute("aria-valuenow", String(seconds));
      navigator.mediaSession.playbackState = "playing";
    };
  </script>`;

/** Deezer's page: its audio kept out of the page, a bar that says where it is in parts of a second, and nothing told the browser of playing. */
const deezerPage = `<!doctype html><title>Player</title><body>
  <input type="range" data-testid="progress_bar" aria-valuemin="0" aria-valuenow="0" aria-valuemax="${LENGTH_S}">
  <script>
    let timer;
    window.say = (title, artist) => { navigator.mediaSession.metadata = new MediaMetadata({ title, artist, album: "" }); };
    // As Deezer's does, the bar moves on about four times a second from [seconds].
    window.go = (seconds) => {
      clearInterval(timer);
      const bar = document.querySelector("input");
      const started = performance.now();
      const move = () => bar.setAttribute("aria-valuenow", String(seconds + (performance.now() - started) / 1000));
      move();
      timer = setInterval(move, 260);
    };
  </script>`;

const profile = await mkdtemp(join(tmpdir(), "crosstune-e2e-panel-"));
// --lang picks the extension's strings. The browser's own language, which translations go into, is the system's:
// [reads] sets it, as LANGUAGE does on Linux.
const launch = (lang, extensionArgs = [`--disable-extensions-except=${extension}`, `--load-extension=${extension}`], reads = undefined) =>
  chromium.launchPersistentContext(profile, {
    ...(reads === undefined ? {} : { env: { ...process.env, LANGUAGE: reads } }),
    ...(process.env.CHROME ? { executablePath: process.env.CHROME } : { channel: "chromium" }),
    viewport: { width: 400, height: 720 },
    ignoreDefaultArgs: ["--disable-extensions"],
    args: [...extensionArgs, "--autoplay-policy=no-user-gesture-required", "--mute-audio", `--lang=${lang}`],
  });

let context = await launch("en-US");
/** What each lyrics site is asked, and how it answers. Changed as the states need. */
let lyricsSites = new Map();
const asked = [];
const unplanned = [];

async function answer(route) {
  const request = route.request();
  const url = request.url();
  if (/^https:\/\/(music|www)\.youtube\.com\/watch/.test(url)) return route.fulfill({ contentType: "text/html", body: musicPage });
  if (url.startsWith("https://music.amazon.com/albums/")) return route.fulfill({ contentType: "text/html", body: musicPage });
  if (/^https:\/\/soundcloud\.com\/some-uploader\//.test(url)) return route.fulfill({ contentType: "text/html", body: soundcloudPage });
  if (/^https:\/\/www\.deezer\.com\/track\//.test(url)) return route.fulfill({ contentType: "text/html", body: deezerPage });
  asked.push(url);
  for (const [start, reply] of lyricsSites) {
    if (url.startsWith(start)) return typeof reply === "function" ? reply(route) : route.fulfill(reply);
  }
  unplanned.push(url);
  return route.abort();
}
await context.route(/^https?:/, answer);

const nothing = () =>
  new Map([
    ["https://lrclib.net/", { contentType: "application/json", body: "[]" }],
    ["https://music.youtube.com/youtubei/v1/", { contentType: "application/json", body: "{}" }],
    ["https://music.163.com/", { contentType: "application/json", body: '{"result":{"songs":[]},"code":200}' }],
    ["https://solr.sscdn.co/", { contentType: "text/javascript", body: 'LetrasSug({"response":{"docs":[]}})' }],
    ["https://genius.com/api/search/multi", { contentType: "application/json", body: '{"response":{"sections":[]}}' }],
    ["https://itunes.apple.com/search", { contentType: "application/json", body: '{"resultCount":0,"results":[]}' }],
    ["https://api.deezer.com/search/track", { contentType: "application/json", body: '{"data":[],"total":0}' }],
  ]);

async function extensionId(from) {
  const worker = from.serviceWorkers()[0] ?? (await from.waitForEvent("serviceworker"));
  return new URL(worker.url()).host;
}

async function openPanel(from) {
  const panel = await from.newPage();
  await panel.goto(`chrome-extension://${await extensionId(from)}/panel.html`);
  return panel;
}

const shown = (panel) => panel.locator("#message").innerText();

/** A state: its words, and an icon that's really drawn. */
async function waitForRegistration(page) {
  const deadline = Date.now() + 5_000;
  while (!(await page.evaluate(async () => (await chrome.scripting.getRegisteredContentScripts()).some((item) => item.id === "amazon-music")))) {
    assert.ok(Date.now() < deadline, "Amazon Music content script was not registered");
    await page.waitForTimeout(100);
  }
}

async function waitForMessage(panel, words) {
  await panel.waitForFunction((expected) => document.getElementById("message")?.textContent === expected && !document.getElementById("state").hidden, words, { timeout: 15_000 });
  assert.equal(await panel.locator("#state > svg:visible").count(), 1, `one icon with "${words}"`);
}

async function waitForWords(panel, line) {
  await panel.waitForFunction((expected) => !document.getElementById("words").hidden && [...document.querySelectorAll("#words p")].some((p) => p.firstChild?.textContent === expected), line, { timeout: 15_000 });
}

// The previous page can have identical lyrics. Wait for the new player's own clock.
async function waitForPlayer(panel, title) {
  await panel.bringToFront();
  await panel.waitForFunction((name) => document.getElementById("title").textContent === name, title, { timeout: 15_000 });
  const song = await panel.evaluate(async (name) =>
    Object.values(await chrome.storage.session.get(null)).find((kept) => kept?.title === name), title);
  assert.ok(song, `no player for ${title}`);
  await waitForWords(panel, FIRST_LINE);
  await panel.waitForFunction((id) => {
    const words = document.getElementById("words");
    return words.classList.contains("following") && JSON.parse(words.dataset.playback ?? "null")?.tabId === id;
  }, song.tabId, { timeout: 5_000 });
}

async function shot(panel, name) {
  await mkdir(shots, { recursive: true });
  await panel.bringToFront();
  await panel.screenshot({ path: join(shots, `${name}.png`), animations: "disabled" });
}

/** The narrowest side panel with the largest text a browser offers: nothing runs off the side, and the tools stay big enough to tap. */
async function fitsLargest(panel, name) {
  const before = panel.viewportSize();
  await panel.setViewportSize({ width: 320, height: 568 });
  await panel.evaluate(() => { document.documentElement.style.fontSize = "200%"; });
  const look = await panel.evaluate(() => {
    const size = (node) => node.getBoundingClientRect();
    const seen = [...document.querySelectorAll(".tool, #action, #translate-failed, #message, #title, #artist, #words p, #words .layer")].filter((node) => !node.closest("[hidden]") && !node.hidden);
    return {
      sideways: document.documentElement.scrollWidth - document.documentElement.clientWidth,
      past: seen.filter((node) => size(node).right > innerWidth + 0.5 || size(node).left < -0.5).map((node) => node.id || node.textContent),
      small: [...document.querySelectorAll(".tool, #action, #translate-failed")].filter((node) => !node.hidden && (size(node).height < 48 || (node.classList.contains("tool") && size(node).width < 48))).map((node) => node.id),
    };
  });
  await shot(panel, `${name}-largest`);
  await panel.evaluate(() => { document.documentElement.style.fontSize = ""; });
  await panel.setViewportSize(before);
  assert.deepEqual(look, { sideways: 0, past: [], small: [] }, `${name} at the largest text`);
}

async function both(panel, name) {
  await panel.emulateMedia({ colorScheme: "light" });
  await shot(panel, `${name}-light`);
  await panel.emulateMedia({ colorScheme: "dark" });
  await shot(panel, `${name}-dark`);
  await panel.emulateMedia({ colorScheme: "light" });
  await fitsLargest(panel, name);
}

const steps = [];
async function step(name, run) {
  await run();
  steps.push(name);
  console.log(`OK: ${name}`);
}

let failed = false;
try {
  let panel = await openPanel(context);

  await step("no song: it says to play one", async () => {
    await waitForMessage(panel, "Play a song on a music site");
    assert.equal(await panel.locator("#song").isVisible(), false);
    assert.deepEqual(asked, []);
    await both(panel, "no-song");
  });

  const music = await context.newPage();
  await music.goto("https://music.youtube.com/watch?v=abc");

  await step("looking: it shows it's looking, and the song's name", async () => {
    let release;
    const held = new Promise((resolve) => { release = resolve; });
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", async (route) => {
      await held;
      await route.fulfill({ contentType: "application/json", body: lrclibAfrica });
    });
    await music.evaluate(() => { window.say("Africa", "Toto"); return window.go(1); });
    await panel.locator("#skeleton").waitFor({ state: "visible", timeout: 15_000 });
    assert.equal(await panel.locator("#state").getAttribute("aria-busy"), "true");
    assert.equal(await panel.locator("#state").getAttribute("aria-label"), "Looking for the lyrics");
    assert.equal(await panel.locator("#title").innerText(), "Africa");
    assert.equal(await panel.locator("#artist").innerText(), "Toto");
    await both(panel, "loading");
    release();
  });

  await step("words: they come, and follow the music", async () => {
    await waitForWords(panel, FIRST_LINE);
    assert.ok(asked.some((url) => url.includes("track_name=Africa&artist_name=Toto")));
    assert.ok(!asked.some((url) => /genius|sscdn|letras/.test(new URL(url).hostname)), "timed words for this recording need none without times");
    await music.evaluate(() => window.go(15.4));
    await panel.bringToFront();
    await panel.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, SECOND_LINE, { timeout: 5_000 });
    assert.ok(await panel.locator("#words").evaluate((node) => node.classList.contains("following")));
    await both(panel, "words");
  });

  await step("words: the theme's colors read in both", async () => {
    const colors = () => panel.evaluate(() => [getComputedStyle(document.body).backgroundColor, getComputedStyle(document.querySelector("#words p.now")).color]);
    await panel.emulateMedia({ colorScheme: "light" });
    const light = await colors();
    await panel.emulateMedia({ colorScheme: "dark" });
    const dark = await colors();
    await panel.emulateMedia({ colorScheme: "light" });
    assert.notDeepEqual(light, dark);
    assert.notEqual(light[0], light[1]);
    assert.notEqual(dark[0], dark[1]);
  });

  await step("an ad: it isn't looked up, and the words stay", async () => {
    const before = asked.length;
    await music.evaluate(() => { window.ad(true); window.say("Buy our soap", "A Brand"); });
    await panel.waitForTimeout(2_500);
    assert.equal(asked.length, before);
    assert.equal(await panel.locator("#title").innerText(), "Africa");
    await music.evaluate(() => { window.say("Africa", "Toto"); window.ad(false); });
  });

  await step("no lyrics: it says so, once everyone has answered", async () => {
    lyricsSites = nothing();
    await music.evaluate(() => window.say("Song Nobody Has", "Nobody"));
    await waitForMessage(panel, "No lyrics for this song");
    assert.equal(await panel.locator("#action").isVisible(), false);
    await both(panel, "no-lyrics");
  });

  await step("Genius: its words appear when the other sources have none", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://genius.com/api/search/multi", {
      contentType: "application/json",
      body: JSON.stringify({ response: { sections: [{ hits: [{ type: "song", result: { title: "Paper Boats", artist_names: "River Band", path: "/river-band-paper-boats-lyrics" } }] }] } }),
    });
    lyricsSites.set("https://genius.com/river-band-paper-boats-lyrics", {
      contentType: "text/html", body: '<div data-lyrics-container="true">Paper Boats Lyrics<br>[Verse]<br>Paper boats along the river</div>',
    });
    await music.evaluate(() => window.say("Paper Boats", "River Band"));
    await waitForWords(panel, FIRST_LINE);
    assert.ok(asked.some((url) => url.startsWith("https://genius.com/river-band-paper-boats-lyrics")));
  });

  await step("an instrumental: it says so", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: JSON.stringify([{ trackName: "Interlude", artistName: "Band", instrumental: true }]) });
    await music.evaluate(() => window.say("Interlude", "Band"));
    await waitForMessage(panel, "Instrumental");
  });

  await step("sites that won't answer: it isn't called no lyrics, and Retry asks again", async () => {
    lyricsSites = new Map([...nothing().keys()].map((site) => [site, (route) => route.abort()]));
    await music.evaluate(() => window.say("Africa", "Toto"));
    // Asked and known earlier in this run, so it's another song that shows this.
    await music.evaluate(() => window.say("Another Song", "Toto"));
    await waitForMessage(panel, "Couldn't reach the lyrics sites");
    assert.equal(await panel.locator("#action").innerText(), "Retry");
    await both(panel, "unavailable");
    lyricsSites = nothing();
    await panel.locator("#action").click();
    await waitForMessage(panel, "No lyrics for this song");
  });

  await step("offline: it says so, and looks again when back", async () => {
    lyricsSites = new Map([...nothing().keys()].map((site) => [site, (route) => route.abort()]));
    await context.setOffline(true);
    await music.evaluate(() => window.say("Song While Offline", "Toto"));
    await waitForMessage(panel, "You're offline");
    await both(panel, "offline");
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"Song While Offline"') });
    await context.setOffline(false);
    await waitForWords(panel, FIRST_LINE);
  });

  await step("a late matching duration keeps the lyrics offline", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"Late Duration"') });
    await music.evaluate(() => { window.unload(); window.say("Late Duration", "Toto"); });
    await panel.bringToFront();
    await panel.waitForFunction(() => document.getElementById("title").textContent === "Late Duration");
    await waitForWords(panel, FIRST_LINE);
    await context.setOffline(true);
    try {
      await panel.waitForFunction(() => !navigator.onLine);
      await music.evaluate((seconds) => { window.load(seconds); return window.go(1); }, LENGTH_S);
      const deadline = Date.now() + 5_000;
      while (!(await panel.evaluate(async () => Object.values(await chrome.storage.session.get(null))
        .some((song) => song?.title === "Late Duration" && song.lengthMs)))) {
        assert.ok(Date.now() < deadline, "the offline player did not report its duration");
        await panel.waitForTimeout(100);
      }
      await music.evaluate(() => window.go(15.4));
      await panel.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, SECOND_LINE, { timeout: 4_000 });
    } finally {
      await shot(panel, "late-duration");
      await context.setOffline(false);
    }
  });

  await step("a player slow to say how long the recording is: the words as long as it win", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"Slow Player"') });
    await music.evaluate(() => { window.unload(); window.say("Slow Player", "Toto"); });
    await panel.waitForFunction(() => document.getElementById("title").textContent === "Slow Player");
    await waitForWords(panel, FIRST_LINE);
    await music.evaluate(() => { window.load(340); return window.go(40.6); });
    await panel.bringToFront();
    // Only the copy timed for 340 seconds has its first line there; the other's has it at 10.5.
    await panel.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, FIRST_LINE, { timeout: 15_000 });
  });

  await step("switching recordings without closing the panel replaces the old timings", async () => {
    await music.evaluate((seconds) => { window.load(seconds); return window.go(15.4); }, LENGTH_S);
    await panel.bringToFront();
    try {
      await panel.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, SECOND_LINE, { timeout: 4_000 });
    } finally {
      await shot(panel, "recording-changed");
    }
    await music.evaluate(() => window.go(1));
  });

  await step("a preview keeps its words offline without taking over full recording timing", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: JSON.stringify([
      { trackName: "Two Copies", artistName: "Toto", syncedLyrics: "[00:10.00]Preview\n[04:20.00]End" },
      { trackName: "Two Copies", artistName: "Toto", duration: 295, syncedLyrics: "[00:14.00]Recording\n[04:21.00]End" },
    ]) });
    const play = async (seconds) => music.evaluate(async (length) => {
      window.load(length);
      window.say("Two Copies", "Toto");
      await window.go(1);
      document.querySelector("audio").pause();
    }, seconds);
    const preview = async () => {
      await play(30);
      await waitForWords(panel, "Preview");
      assert.equal(await panel.locator("#words p.now").count(), 0);
    };
    const recording = async () => {
      await play(295.2);
      await waitForWords(panel, "Recording");
      // Wait for a fresh clock poll after the lookup. This used to select the preview again.
      await music.evaluate(() => { document.querySelector("audio").currentTime = 11.828; });
      await panel.waitForFunction(() => JSON.parse(document.getElementById("words").dataset.playback ?? "null")?.positionMs === 11828);
      assert.equal(await panel.locator("#words p.now").count(), 0);
      await music.evaluate(() => { document.querySelector("audio").currentTime = 14.2; });
      await panel.waitForFunction(() => document.querySelector("#words p.now")?.textContent === "Recording");
    };
    await panel.bringToFront();
    await preview();
    await recording();
    await context.setOffline(true);
    try {
      await panel.waitForFunction(() => !navigator.onLine);
      await preview();
      await recording();
    } finally {
      await context.setOffline(false);
      await music.evaluate((seconds) => { window.load(seconds); return window.go(1); }, LENGTH_S);
    }
  });

  await step("a site with no media element, SoundCloud: the words follow its progress bar, within the second", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"Barely Audible"') });
    // SoundCloud is also asked whose song the page is, to find it on other services.
    lyricsSites.set("https://soundcloud.com/oembed", { contentType: "application/json", body: "{}" });
    const sound = await context.newPage();
    await sound.goto("https://soundcloud.com/some-uploader/barely-audible");
    assert.equal(await sound.locator("audio, video").count(), 0);
    await sound.evaluate(() => { window.say("Barely Audible", "Toto"); window.go(1); });
    await waitForPlayer(panel, "Barely Audible");
    // The bar says 15 and stays: the line starts at 15.5 less the panel's 0.3 s lead, so it takes the
    // time since the bar moved, which a reading in whole seconds has none of, to light it.
    await sound.evaluate(() => window.go(15));
    await panel.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, SECOND_LINE, { timeout: 5_000 });
    assert.equal(await sound.evaluate(() => document.querySelector(".playbackTimeline__progressWrapper").getAttribute("aria-valuenow")), "15");
    await sound.close();
  });

  await step("Deezer, with no media element and a bar in parts of a second: the words follow it", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"Deezer Song"') });
    // Deezer's own API is asked about the track too, to open it in the service picked; it has no such track.
    lyricsSites.set("https://api.deezer.com/", { contentType: "application/json", body: '{"error":{"type":"DataException","message":"no data","code":800}}' });
    const deezer = await context.newPage();
    await deezer.goto("https://www.deezer.com/track/123");
    assert.equal(await deezer.locator("audio, video").count(), 0);
    await deezer.evaluate(() => { window.say("Deezer Song", "Toto"); window.go(1); });
    await waitForPlayer(panel, "Deezer Song");
    await deezer.evaluate(() => window.go(14.5));
    await panel.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, SECOND_LINE, { timeout: 5_000 });
    // Playing, as its bar moves, though the page told the browser nothing.
    const song = await panel.evaluate(async () => Object.values(await chrome.storage.session.get(null)).find((kept) => kept?.title === "Deezer Song"));
    assert.equal(song?.playing, true);
    assert.equal(song?.lengthMs, LENGTH_S * 1000);
    await deezer.close();
  });

  await step("Amazon Music plays the requested row when its label is behind the track controls", async () => {
    const album = await context.newPage();
    try {
      await album.evaluate(() => {
        for (const title of ["Rosanna", "Africa"]) {
          const row = document.body.appendChild(document.createElement("music-text-row"));
          const root = row.attachShadow({ mode: "open" });
          root.innerHTML = `<div role="button" aria-label="${title}" style="pointer-events:none">${title}</div>
            <button aria-label="Play">Play</button>`;
          root.querySelector("button").onclick = () => { document.title = title; };
        }
      });
      const chosen = await clickAvailable(SITES.amazonmusic.play, async (selector) => {
        const button = album.locator(selector).filter({ visible: true }).first();
        if (!(await button.isVisible())) return false;
        await button.click({ timeout: 2_000 });
        return true;
      });
      assert.ok(chosen);
      assert.equal(await album.title(), "Africa");
    } finally {
      await album.close();
    }
  });

  await step("Amazon Music: existing players work while optional access is withheld", async () => {
    const settings = await context.newPage();
    await settings.goto(`chrome-extension://${await extensionId(context)}/options.html`);
    await settings.locator("#allow-amazon").waitFor();
    assert.equal(await settings.locator("#access").isVisible(), false);
    assert.equal(await settings.evaluate(() => chrome.permissions.contains({ origins: ["https://music.amazon.com/*"] })), false);
    await assert.rejects(waitForAmazon(settings, false), /Allow Amazon Music/);
    await shot(settings, "optional-amazon");
    await settings.close();
    const amazon = await context.newPage();
    await amazon.goto(`chrome-extension://${await extensionId(context)}/options.html`);
    const amazonId = await amazon.evaluate(async () => (await chrome.tabs.getCurrent()).id);
    await amazon.goto("https://music.amazon.com/albums/B00138F0MQ?trackAsin=B00137O9J2");
    await amazon.evaluate(() => { window.say("Amazon Song", "Toto"); return window.go(1); });
    await panel.bringToFront();
    await waitForRegistration(panel);
    await assert.rejects(panel.evaluate((id) => chrome.tabs.sendMessage(id, { type: "crosstune-position" }), amazonId),
      /Receiving end does not exist/);
    await amazon.close();
  });

  await step("Amazon Music: after a host grant the player names the song and its words follow", async () => {
    // Headless Chromium cannot accept the browser's optional site prompt. Give a disposable
    // copy only that host at install time. Its content script still needs dynamic registration.
    const temp = await mkdtemp(join(tmpdir(), "crosstune-amazon-"));
    const granted = join(temp, "extension");
    try {
      await cp(extension, granted, { recursive: true });
      const path = join(granted, "manifest.json");
      const manifest = JSON.parse(await readFile(path, "utf8"));
      assert.deepEqual(manifest.optional_host_permissions, ["https://music.amazon.com/*"]);
      manifest.host_permissions.push(...manifest.optional_host_permissions);
      delete manifest.optional_host_permissions;
      await writeFile(path, JSON.stringify(manifest));
      const browser = await chromium.launchPersistentContext(join(temp, "profile"), {
        ...(process.env.CHROME ? { executablePath: process.env.CHROME } : { channel: "chromium" }),
        ignoreDefaultArgs: ["--disable-extensions"],
        args: [`--disable-extensions-except=${granted}`, `--load-extension=${granted}`, "--autoplay-policy=no-user-gesture-required", "--mute-audio"],
      });
      try {
        await browser.route(/^https?:/, answer);
        lyricsSites = nothing();
        lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"Amazon Song"') });
        const lyrics = await openPanel(browser);
        await waitForAmazon(lyrics, false);
        await waitForRegistration(lyrics);
        const amazon = await browser.newPage();
        await amazon.goto("https://music.amazon.com/albums/B00138F0MQ?trackAsin=B00137O9J2");
        await amazon.evaluate(() => { window.say("Amazon Song", "Toto"); return window.go(1); });
        await lyrics.bringToFront();
        await lyrics.getByText("Amazon Song", { exact: true }).waitFor({ timeout: 5_000 });
        await waitForWords(lyrics, FIRST_LINE);
        await amazon.evaluate(() => window.go(15.4));
        await lyrics.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, SECOND_LINE, { timeout: 5_000 });

        await step("Amazon Music follows its transport slider when there is no audio element", async () => {
          await amazon.evaluate((seconds) => {
            window.unload();
            const transport = document.createElement("div");
            transport.id = "transport";
            transport.innerHTML = '<div id="progress-container" role="slider" aria-valuemin="0" aria-valuenow="11"></div>';
            transport.firstElementChild.setAttribute("aria-valuemax", String(seconds));
            document.body.append(transport);
            navigator.mediaSession.playbackState = "playing";
          }, LENGTH_S);
          await lyrics.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, FIRST_LINE, { timeout: 5_000 });
          await amazon.evaluate(() => document.getElementById("progress-container").setAttribute("aria-valuenow", "16"));
          await lyrics.waitForFunction((line) => document.querySelector("#words p.now")?.textContent === line, SECOND_LINE, { timeout: 5_000 });
          const clock = await lyrics.evaluate(() => JSON.parse(document.getElementById("words").dataset.playback));
          assert.equal(clock.durationMs, LENGTH_S * 1000);
          assert.ok(clock.positionMs >= 16_000 && clock.positionMs < 17_000);
        });
      } finally {
        await browser.close();
      }
    } finally {
      await rm(temp, { recursive: true, force: true });
    }
  });

  await step("an English song for an English reader: nothing to translate, and nothing sent", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"English Song"') });
    await music.evaluate(() => window.say("English Song", "Toto"));
    await waitForWords(panel, FIRST_LINE);
    await panel.waitForTimeout(1_000);
    assert.equal(await panel.locator("#translate").isVisible(), false);
    assert.equal(await panel.locator("#latin").isVisible(), false);
  });

  await step("readings: a Japanese song has the tool, off until it's pressed, then kana over its kanji, sending nothing and not copied", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibJapanese });
    await music.evaluate(() => window.say("Japanese Song", "Toto"));
    await waitForWords(panel, "川に浮かぶ紙の舟");
    const before = asked.length;
    await panel.locator("#readings").waitFor({ state: "visible" });
    assert.equal(await panel.locator("#readings").innerText(), "あ");
    assert.equal(await panel.locator("#readings").getAttribute("aria-pressed"), "false");
    assert.equal(await panel.locator("#readings").getAttribute("aria-label"), "Readings over the words");
    assert.equal(await panel.locator("#words ruby").count(), 0);
    await panel.locator("#readings").click();
    assert.equal(await panel.locator("#readings").getAttribute("aria-pressed"), "true");
    const parts = await panel.locator("#words p").evaluateAll((lines) => lines.map((line) => [...line.childNodes].map((part) => part.nodeName === "RUBY" ? `${part.firstChild.textContent}:${part.lastChild.textContent}` : part.textContent).join(" ")));
    assert.deepEqual(parts, JAPANESE.map(([, japanese]) => japanese));
    assert.equal(await panel.evaluate(() => { getSelection().selectAllChildren(document.querySelector("#words p")); const copied = getSelection().toString(); getSelection().removeAllRanges(); return copied.trim(); }), "川に浮かぶ紙の舟");
    assert.deepEqual(asked.slice(before), []);
    await panel.locator("#words p.now").waitFor();
    await both(panel, "readings");
    await panel.locator("#readings").click();
    assert.equal(await panel.locator("#words ruby").count(), 0);
  });

  await step("Latin letters: a Korean song has the tool, off until it's pressed, then each line in Latin letters, sending nothing", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibKorean });
    await music.evaluate(() => window.say("Korean Song", "Toto"));
    await waitForWords(panel, "강물 따라 종이배");
    await panel.locator("#latin").waitFor({ state: "visible" });
    assert.equal(await panel.locator("#latin").getAttribute("aria-pressed"), "false");
    assert.equal(await panel.locator("#latin").getAttribute("aria-label"), "In Latin letters");
    assert.equal(await panel.locator("#words .layer").count(), 0);
    const before = asked.length;
    await panel.locator("#latin").click();
    assert.equal(await panel.locator("#latin").getAttribute("aria-pressed"), "true");
    assert.deepEqual(await panel.locator("#words .latin").allInnerTexts(), ["gangmul ttara jongibae", "achimi ol ttaekkaji noraehaesseo", "changmunmada deungburi isseo", "bameun ireumeul ijeo"]);
    assert.deepEqual(asked.slice(before), []);
    // The words are there a moment before the player says where it is.
    await panel.locator("#words p.now").waitFor();
    await both(panel, "latin");
  });

  await step("translation: the tool sends nothing until it's pressed, then each line's translation is under it", async () => {
    // A Korean song for an English reader: the tool is there, and nothing has gone to Google.
    await panel.locator("#translate").waitFor({ state: "visible" });
    assert.equal(await panel.locator("#translate").getAttribute("aria-pressed"), "false");
    assert.ok(!asked.some((url) => url.startsWith(GOOGLE) || url.startsWith(MYMEMORY)), "nothing translated before it's asked");
    let release;
    const held = new Promise((resolve) => { release = resolve; });
    lyricsSites.set(GOOGLE, async (route) => { await held; return google(route); });
    await panel.locator("#translate").click();
    // While it's on its way, the tool says so.
    await panel.waitForFunction(() => document.getElementById("translate").getAttribute("aria-busy") === "true", null, { timeout: 5_000 });
    release();
    await panel.waitForFunction(() => document.querySelectorAll("#words .translation").length === 4, null, { timeout: 15_000 });
    assert.deepEqual(await panel.locator("#words .translation").allInnerTexts(), KOREAN.map(([english]) => english));
    assert.equal(await panel.locator("#words .translation").first().getAttribute("lang"), "en-US");
    assert.equal(await panel.locator("#translate").getAttribute("aria-busy"), "false");
    assert.equal(await panel.locator("#translate-failed").isVisible(), false);
    // The words still follow the music, with what's under them.
    await music.evaluate(() => window.go(15.4));
    await panel.bringToFront();
    await panel.waitForFunction((line) => document.querySelector("#words p.now")?.firstChild?.textContent === line, KOREAN[1][1], { timeout: 5_000 });
    await both(panel, "translation");
    assert.equal(await panel.evaluate(async () => (await chrome.storage.local.get("translate")).translate), true);
  });

  await step("translation on, a song in the reader's own language: nothing is sent, nor once the panel is reopened", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"English Song Again"') });
    const before = asked.length;
    const translated = () => asked.slice(before).filter((url) => url.startsWith(GOOGLE) || url.startsWith(MYMEMORY));
    await music.evaluate(() => window.say("English Song Again", "Toto"));
    await waitForWords(panel, FIRST_LINE);
    await panel.waitForTimeout(1_500);
    assert.equal(await panel.locator("#translate").isVisible(), false);
    assert.deepEqual(translated(), []);
    await panel.close();
    panel = await openPanel(context);
    await waitForWords(panel, FIRST_LINE);
    await panel.waitForTimeout(1_500);
    assert.equal(await panel.evaluate(async () => (await chrome.storage.local.get("translate")).translate), true);
    assert.equal(await panel.locator("#translate").isVisible(), false);
    assert.deepEqual(translated(), []);
  });

  await step("translation on, a song mixing languages: only the lines not sure to be in the reader's go", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibMixed });
    const sent = [];
    lyricsSites.set(GOOGLE, (route) => { sent.push(...new URLSearchParams(route.request().postData() ?? "").getAll("q")); return google(route); });
    await music.evaluate(() => window.say("Mixed Song", "Toto"));
    await waitForWords(panel, MIXED[0][1]);
    await panel.waitForFunction(() => document.querySelectorAll("#words .translation").length === 2, null, { timeout: 15_000 });
    assert.deepEqual(sent, [MIXED[1][1], MIXED[3][1]]);
    assert.ok(!asked.some((url) => url.startsWith(MYMEMORY)), "MyMemory isn't asked while Google answers");
  });

  await step("translation that couldn't be had: it says so in words, and Retry asks again", async () => {
    // Lines new to it, as lines translated a moment ago aren't sent again.
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibKorean.replaceAll('"Korean Song"', '"Another Korean Song"').replaceAll("종이배", "종이배야") });
    lyricsSites.set(GOOGLE, (route) => route.abort());
    lyricsSites.set(MYMEMORY, (route) => route.abort());
    await music.evaluate(() => window.say("Another Korean Song", "Toto"));
    await waitForWords(panel, "강물 따라 종이배야");
    await panel.locator("#translate-failed").waitFor({ state: "visible", timeout: 15_000 });
    assert.equal(await panel.locator("#translate-failed").innerText(), "Couldn't translate just now.");
    assert.equal(await panel.locator("#words .translation").count(), 0);
    assert.ok(asked.some((url) => url.startsWith(MYMEMORY)), "MyMemory is asked when Google won't answer");
    await both(panel, "translation-failed");
    lyricsSites.set(GOOGLE, google);
    await panel.locator("#translate-failed").focus();
    await panel.keyboard.press("Enter");
    await panel.waitForFunction(() => document.querySelectorAll("#words .translation").length > 0, null, { timeout: 15_000 });
    assert.equal(await panel.locator("#translate-failed").isVisible(), false);
    // The row is gone: focus is on the tool it belonged to, not lost.
    assert.equal(await panel.evaluate(() => document.activeElement?.id), "translate");
    // Off again: the songs after this are sent nowhere.
    await panel.locator("#translate").click();
    await panel.locator("#latin").click();
    assert.equal(await panel.locator("#words .layer").count(), 0);
  });

  await step("translation pressed offline: it says so in words, and translates once back", async () => {
    await context.setOffline(true);
    // A song the panel already has the words of.
    await music.evaluate(() => window.say("Mixed Song", "Toto"));
    await waitForWords(panel, MIXED[0][1]);
    await panel.locator("#translate").click();
    await panel.locator("#translate-failed").waitFor({ state: "visible", timeout: 5_000 });
    assert.equal(await panel.locator("#translate-failed").innerText(), "You're offline");
    assert.equal(await panel.locator("#translate").getAttribute("aria-pressed"), "true");
    assert.equal(await panel.locator("#translate").getAttribute("aria-busy"), "false");
    await both(panel, "translation-offline");
    // Asked again offline, it says so again, and focus stays.
    await panel.locator("#translate-failed").focus();
    await panel.keyboard.press("Enter");
    assert.equal(await panel.evaluate(() => document.activeElement?.id), "translate");
    await panel.locator("#translate-failed").waitFor({ state: "visible", timeout: 5_000 });
    assert.equal(await panel.locator("#translate-failed").innerText(), "You're offline");
    await context.setOffline(false);
    await panel.waitForFunction(() => document.querySelectorAll("#words .translation").length === 2, null, { timeout: 15_000 });
    assert.equal(await panel.locator("#translate-failed").isVisible(), false);
    await panel.locator("#translate").click();
    assert.equal(await panel.locator("#words .layer").count(), 0);
  });

  await step("the network gone while translation is asked: it says offline, and translates once back", async () => {
    // Lines new to it, so they're asked for.
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibKorean.replaceAll('"Korean Song"', '"A Third Korean Song"').replaceAll("종이배", "종이배는") });
    await music.evaluate(() => window.say("A Third Korean Song", "Toto"));
    await waitForWords(panel, "강물 따라 종이배는");
    const dropped = async (route) => { await context.setOffline(true); return route.abort(); };
    lyricsSites.set(GOOGLE, dropped);
    lyricsSites.set(MYMEMORY, dropped);
    await panel.locator("#translate").click();
    await panel.locator("#translate-failed").waitFor({ state: "visible", timeout: 15_000 });
    assert.equal(await panel.locator("#translate-failed").innerText(), "You're offline");
    assert.equal(await panel.locator("#words .translation").count(), 0);
    lyricsSites.set(GOOGLE, google);
    await context.setOffline(false);
    await panel.waitForFunction(() => document.querySelectorAll("#words .translation").length > 0, null, { timeout: 15_000 });
    assert.equal(await panel.locator("#translate-failed").isVisible(), false);
    await panel.locator("#translate").click();
    assert.equal(await panel.locator("#words .layer").count(), 0);
  });

  await step("a video that isn't music: its name goes nowhere", async () => {
    const video = await context.newPage();
    await video.goto("https://www.youtube.com/watch?v=def");
    const before = asked.length;
    await video.evaluate(() => { window.say("My cat sleeping", "Someone", ""); return window.go(1); });
    await panel.waitForTimeout(2_500);
    assert.deepEqual(asked.slice(before), []);
    await video.close();
  });

  await step("the panel closed: nothing is looked up", async () => {
    await panel.close();
    const before = asked.length;
    await music.evaluate(() => window.say("Song With The Panel Closed", "Toto"));
    await music.waitForTimeout(2_500);
    assert.deepEqual(asked.slice(before), []);
  });

  await step("reopened: it picks up what's playing, even with the worker asleep or not", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"Song With The Panel Closed"') });
    const again = await openPanel(context);
    await waitForWords(again, FIRST_LINE);
    assert.equal(await again.locator("#title").innerText(), "Song With The Panel Closed");
    await again.close();
  });

  await step("lines in Korean, Japanese and Chinese at the largest text: a Korean word stays on one line, and the rest still wrap", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibWrapping });
    const wrapping = await openPanel(context);
    await music.evaluate(() => window.say("Wrapping Song", "Toto"));
    await waitForWords(wrapping, WRAPPING[0]);
    await wrapping.evaluate(() => { document.documentElement.style.fontSize = "200%"; });
    // 320 px is the narrowest side panel; 300 px is where Japanese and Chinese rows, broken anywhere, start with 、 or 。.
    const looks = {};
    for (const width of [300, 320]) {
      await wrapping.setViewportSize({ width, height: 568 });
      looks[width] = await wrapping.evaluate(() => {
        const lines = [...document.querySelectorAll("#words p")];
        const split = [];
        for (const line of lines.filter((p) => /\p{Script=Hangul}/u.test(p.firstChild?.textContent ?? ""))) {
          const text = line.firstChild;
          for (const word of text.textContent.matchAll(/\S+/g)) {
            const range = document.createRange();
            range.setStart(text, word.index);
            range.setEnd(text, word.index + word[0].length);
            if (range.getClientRects().length > 1) split.push(word[0]);
          }
        }
        // The characters that start a row after the first, of each Japanese and Chinese line.
        const starts = lines.slice(3, 5).flatMap((line) => {
          const text = line.firstChild;
          const found = [];
          let top = null;
          for (let at = 0; at < text.length; at++) {
            const range = document.createRange();
            range.setStart(text, at);
            range.setEnd(text, at + 1);
            const rect = range.getClientRects()[0];
            if (rect === undefined) continue;
            if (top !== null && rect.top > top + 2) found.push(text.data[at]);
            top = rect.top;
          }
          return found;
      });
      const words = document.getElementById("words");
      const scroller = document.querySelector("main");
      return {
        split,
        punctuationFirst: starts.filter((one) => /[、。，]/u.test(one)),
        sideways: [document.documentElement, scroller, words].map((node) => node.scrollWidth - node.clientWidth),
        past: lines.filter((p) => p.getBoundingClientRect().right > innerWidth + 0.5).map((p) => p.firstChild?.textContent),
        rows: lines.map((p) => Math.round(p.getBoundingClientRect().height / parseFloat(getComputedStyle(p).lineHeight))),
      };
      });
      console.log(`  rows of each line at ${width} px and the largest text: ${looks[width].rows.join(", ")}`);
    }
    await shot(wrapping, "wrapping-largest");
    await wrapping.emulateMedia({ colorScheme: "dark" });
    await shot(wrapping, "wrapping-largest-dark");
    await wrapping.emulateMedia({ colorScheme: "light" });
    await wrapping.evaluate(() => document.querySelectorAll("#words p")[3].scrollIntoView());
    await shot(wrapping, "wrapping-largest-long-lines");
    // A translation into Japanese under a Korean line breaks as Japanese does, not as the line it's under. Each
    // run between its 、 is shorter than a row, so under the Korean line's own rule every row would end at one.
    const japanese = "君の名前を、紙の舟を、川沿いを、何度も、".repeat(3);
    lyricsSites.set(GOOGLE, (route) => {
      const lines = new URLSearchParams(route.request().postData() ?? "").getAll("q");
      return route.fulfill({ contentType: "application/json", headers: { "access-control-allow-origin": "*" }, body: JSON.stringify(lines.map(() => [japanese, "ko"])) });
    });
    await wrapping.locator("#translate").click();
    await wrapping.locator("#words p.korean .translation").first().waitFor({ timeout: 15_000 });
    const under = await wrapping.evaluate(() => {
      const layer = document.querySelector("#words p.korean .translation");
      const row = (at) => { const range = document.createRange(); range.setStart(layer.firstChild, at); range.setEnd(layer.firstChild, at + 1); return range.getClientRects()[0]?.top ?? 0; };
      const text = [...layer.textContent];
      return {
        rowEnds: text.slice(0, -1).filter((_, at) => row(at + 1) > row(at) + 2),
        rowStarts: text.filter((_, at) => at > 0 && row(at) > row(at - 1) + 2),
        wordBreak: getComputedStyle(layer).wordBreak,
      };
    });
    await wrapping.locator("#translate").click();
    await wrapping.close();
    assert.ok(under.rowEnds.some((one) => one !== "、"), `the translation under a Korean line breaks between characters: its rows end with ${under.rowEnds.join(" ")}`);
    assert.deepEqual(under.rowStarts.filter((one) => one === "、"), []);
    assert.equal(under.wordBreak, "normal");
    for (const [width, look] of Object.entries(looks)) {
      assert.deepEqual({ split: look.split, punctuationFirst: look.punctuationFirst, sideways: look.sideways, past: look.past }, { split: [], punctuationFirst: [], sideways: [0, 0, 0], past: [] }, `at ${width} px`);
      // The Japanese, Chinese and long Latin lines are long enough to need more than one row.
      assert.ok(look.rows.slice(3).every((rows) => rows > 1), `each long line wraps at ${width} px: ${look.rows}`);
    }
  });

  await step("reconnecting after the player closes sends none of its lyrics", async () => {
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibKorean });
    lyricsSites.set(GOOGLE, google);
    await music.evaluate(() => window.say("Korean Song", "Toto"));
    const pending = await openPanel(context);
    await waitForWords(pending, "강물 따라 종이배");
    await context.setOffline(true);
    await pending.locator("#translate").click();
    await pending.locator("#translate-failed").waitFor({ state: "visible" });
    await music.close();
    await waitForMessage(pending, "Play a song on a music site");
    const before = asked.length;
    await context.setOffline(false);
    await pending.waitForFunction(() => navigator.onLine);
    // Allow time for language detection and any translation requests it starts.
    await pending.waitForTimeout(1_000);
    assert.deepEqual(asked.slice(before), []);
    await pending.evaluate(() => chrome.storage.local.set({ translate: false }));
    await pending.close();
  });

  assert.deepEqual(unplanned, [], "a request nobody planned for");

  await context.close();
  context = await launch("es");
  await context.route(/^https?:/, answer);
  await step("another language: Spanish, with voseo", async () => {
    const spanish = await openPanel(context);
    await waitForMessage(spanish, "Poné una canción en un sitio de música");
    assert.equal(await spanish.locator("#settings").getAttribute("aria-label"), "Ajustes");
    await shot(spanish, "no-song-es");
  });

  await context.close();
  context = await launch("de");
  await context.route(/^https?:/, answer);
  await step("a long language: German, every message at the largest text", async () => {
    const german = await openPanel(context);
    await waitForMessage(german, "Spiel einen Song auf einer Musikseite ab");
    for (const [key, action] of [["lyricsNoSong"], ["lyricsNone"], ["lyricsInstrumental"], ["lyricsOffline"], ["lyricsUnavailable", "lyricsRetry"], ["optionsAccess", "optionsAllow"]]) {
      await german.evaluate(([messageKey, actionKey]) => {
        document.getElementById("message").textContent = chrome.i18n.getMessage(messageKey);
        const button = document.getElementById("action");
        button.hidden = actionKey === undefined;
        if (actionKey !== undefined) button.textContent = chrome.i18n.getMessage(actionKey);
      }, [key, action]);
      await fitsLargest(german, `${key}-de`);
    }
  });

  await context.close();
  context = await launch("ko", undefined, "ko");
  await context.route(/^https?:/, answer);
  await step("a Korean reader: a translation into Korean keeps each word on one line", async () => {
    const korean = await openPanel(context);
    const playing = await context.newPage();
    await playing.goto("https://music.youtube.com/watch?v=abc");
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica.replaceAll('"Africa"', '"English Song"') });
    lyricsSites.set(GOOGLE, (route) => {
      const lines = new URLSearchParams(route.request().postData() ?? "").getAll("q");
      return route.fulfill({ contentType: "application/json", headers: { "access-control-allow-origin": "*" }, body: JSON.stringify(lines.map(() => [WRAPPING.slice(0, 3).join(" "), "en"])) });
    });
    await playing.evaluate(() => { window.say("English Song", "Toto"); return window.go(1); });
    await waitForWords(korean, FIRST_LINE);
    await korean.evaluate(() => { document.documentElement.style.fontSize = "200%"; });
    await korean.setViewportSize({ width: 300, height: 568 });
    await korean.locator("#translate").click();
    await korean.locator("#words .translation").first().waitFor({ timeout: 15_000 });
    const look = await korean.evaluate(() => {
      const layer = document.querySelector("#words .translation");
      const text = layer.firstChild;
      const split = [];
      for (const word of text.textContent.matchAll(/\S+/g)) {
        const range = document.createRange();
        range.setStart(text, word.index);
        range.setEnd(text, word.index + word[0].length);
        if (range.getClientRects().length > 1) split.push(word[0]);
      }
      return { lang: layer.lang, split, rows: Math.round(layer.getBoundingClientRect().height / parseFloat(getComputedStyle(layer).lineHeight)), sideways: document.documentElement.scrollWidth - document.documentElement.clientWidth };
    });
    await shot(korean, "translation-ko-largest");
    // Off again, as the choice is kept for the panels after this.
    await korean.locator("#translate").click();
    await playing.close();
    assert.equal(look.lang, "ko");
    assert.ok(look.rows > 2, `the translation wraps: ${look.rows} rows`);
    assert.deepEqual(look.split, []);
    assert.equal(look.sideways, 0);
  });

  await context.close();
  context = await launch("en-US", ["--enable-unsafe-extension-debugging"]);
  await context.route(/^https?:/, answer);
  await step("installed with music already playing: the tab is reached without a reload", async () => {
    const playing = await context.newPage();
    await playing.goto("https://music.youtube.com/watch?v=abc");
    await playing.evaluate(() => { window.say("Africa", "Toto"); return window.go(1); });
    lyricsSites = nothing();
    lyricsSites.set("https://lrclib.net/", { contentType: "application/json", body: lrclibAfrica });
    const browser = await context.browser().newBrowserCDPSession();
    const { id } = await browser.send("Extensions.loadUnpacked", { path: extension });
    const installed = await context.newPage();
    await installed.goto(`chrome-extension://${id}/panel.html`);
    await waitForWords(installed, FIRST_LINE);
    assert.equal(await installed.locator("#title").innerText(), "Africa");
  });
} catch (error) {
  failed = true;
  console.error(error);
  console.log(`FAIL after: ${steps.join("; ")}`);
} finally {
  await context.close();
  await rm(profile, { recursive: true, force: true });
}
console.log(failed ? "FAIL" : `OK: ${steps.length} states`);
process.exit(failed ? 1 : 0);
