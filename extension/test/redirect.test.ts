import assert from "node:assert/strict";
import { test } from "node:test";
import { CORE_URL, web } from "./support.ts";

type Navigation = { frameId: number; tabId: number; url: string; timeStamp: number };
type Arrival = Navigation & { transitionQualifiers: string[] };

const VIDEO = "https://music.youtube.com/watch?v=dQw4w9WgXcQ";
const THERE = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
const SONG = "https://www.deezer.com/track/1";
const FOUND = "https://tidal.com/browse/track/9";

test("a link goes where the settings say, once, and never against whoever browses", async (t) => {
  const { promise: slow, resolve: answer } = Promise.withResolvers<Response>();
  const track = { id: 1, title: "Song", artist: { name: "Band" }, duration: 200, isrc: "QZ0000000001" };
  const known = web(t, {
    "https://api.deezer.com/track/1": track,
    "https://api.deezer.com/track/2": async () => (await slow).clone(),
    "https://link.deezer.com/s/2": () => Object.defineProperty(new Response(), "url", { value: "https://www.deezer.com/track/2" }),
    "https://api.tidal.com/v1/tracks?isrc=": { items: [{ id: 9, title: "Song", artists: [{ name: "Band" }], duration: 200 }] },
    "https://music.youtube.com/youtubei/v1/next": {
      currentVideoEndpoint: { watchEndpoint: { watchEndpointMusicSupportedConfigs: { watchEndpointMusicConfig: { musicVideoType: "MUSIC_VIDEO_TYPE_ATV" } } } },
    },
  });
  const settings: Record<string, unknown> = { service: "youtube" };
  const tabs: Record<number, string> = {};
  const sent: string[] = [];
  /** What's told of the navigations to a music page, and of any. */
  const told: ((navigation: Navigation) => void)[] = [];
  const toldOfAny: typeof told = [];
  let arrives = (_page: Arrival) => {};
  let moves = (_page: Omit<Navigation, "timeStamp">) => {};
  const event = { addListener() {} };
  let close = (_id: number) => {};
  let isBroken = true;
  const kept: Record<string, unknown> = {};
  const session = {
    get: async (key: string | null) => {
      if (isBroken) throw new Error("No storage");
      return key === null ? { ...kept } : { [key]: kept[key] };
    },
    set: async (items: object) => void Object.assign(kept, items),
    remove: async (keys: string | string[]) => { for (const key of [keys].flat()) delete kept[key]; },
  };
  Object.assign(globalThis, {
    chrome: {
      runtime: { getURL: () => CORE_URL, getManifest: () => ({ version: "0.0.0" }), onInstalled: event, onMessage: event },
      storage: { local: { get: async (defaults: object) => ({ ...defaults, ...settings }) }, session },
      permissions: { onRemoved: event },
      webNavigation: {
        onBeforeNavigate: { addListener: (listener: (typeof told)[0], only?: object) => void (only === undefined ? toldOfAny : told).push(listener) },
        onCommitted: { addListener: (listener: typeof arrives) => { arrives = listener; } },
        onHistoryStateUpdated: { addListener: (listener: typeof moves) => { moves = listener; } },
      },
      tabs: {
        onRemoved: { addListener: (listener: typeof close) => { close = listener; } },
        update: async (id: number, { url }: { url: string }) => { sent.push(url); tabs[id] = url; },
      },
      sidePanel: { setPanelBehavior() {} },
    },
  });
  await import("../src/background.ts");
  let time = 0;
  const opens = (url: string, { tabId = 1, frameId = 0, after = 5_000 } = {}) => {
    if (frameId === 0) tabs[tabId] = url;
    const navigation = { frameId, tabId, url, timeStamp: (time += after) };
    for (const listener of toldOfAny) listener(navigation);
    if (new URL(url).hostname !== "example.com") told[0]?.(navigation);
  };
  const goes = async (...urls: string[]) => {
    await new Promise<void>((resolve) => setTimeout(resolve, 60));
    assert.deepEqual(sent.splice(0), urls);
  };

  // What couldn't start for one link is started again for the next.
  opens(VIDEO);
  await goes();
  isBroken = false;
  opens(VIDEO);
  await t.waitFor(() => assert.deepEqual(sent.splice(0), [THERE]), { timeout: 5_000 });
  // Going Back lands on it again and stays; opened once more, it goes again.
  opens(VIDEO);
  await goes();
  opens(VIDEO);
  await goes(THERE);
  // So it does once the browser has stopped the extension's own page and started it again.
  told.length = toldOfAny.length = 0;
  const again: string = "../src/background.ts?again";
  await import(again);
  opens(VIDEO);
  await goes();
  opens(VIDEO, { tabId: 17 });
  await goes(THERE);
  assert.deepEqual(Object.keys(kept).filter((key) => key.startsWith("sent:")), ["sent:17"]);
  close(17);
  assert.deepEqual(Object.keys(kept).filter((key) => key.startsWith("sent:")), []);
  // A page inside another, and a link that's there already.
  opens(VIDEO, { tabId: 2, frameId: 3 });
  opens(THERE, { tabId: 2 });
  await goes();
  // Firefox tells of one navigation twice.
  opens(VIDEO, { tabId: 3 });
  opens(VIDEO, { tabId: 3, after: 10 });
  await goes(THERE);

  settings["service"] = "tidal";
  opens(SONG, { tabId: 4 });
  await goes(FOUND);
  settings["enabled"] = false;
  opens(SONG, { tabId: 5 });
  await goes();
  settings["enabled"] = true;
  // One the extension doesn't know, as an older version may have kept, is the usual one.
  settings["service"] = "gone";
  opens(THERE, { tabId: 9 });
  await goes(VIDEO);
  // So is what's no service's name at all.
  settings["service"] = 42;
  opens(THERE, { tabId: 10 });
  await goes(VIDEO);
  settings["service"] = "tidal";
  // The tab goes elsewhere, or is closed, or opens another link, while the first is still looked for.
  opens("https://www.deezer.com/track/2", { tabId: 6 });
  opens("https://example.com/", { tabId: 6 });
  opens("https://www.deezer.com/track/2", { tabId: 7 });
  delete tabs[7];
  close(7);
  opens("https://www.deezer.com/track/2", { tabId: 8 });
  opens(SONG, { tabId: 8 });
  await goes(FOUND);
  // Going Back while a link is looked for stays too.
  opens(SONG, { tabId: 11 });
  await goes(FOUND);
  opens("https://www.deezer.com/track/2", { tabId: 11 });
  opens(SONG, { tabId: 11 });
  // So it does when all that's told is that the page before is back.
  const elsewhere = { frameId: 0, url: "https://example.com/", timeStamp: 0 };
  opens("https://www.deezer.com/track/2", { tabId: 13 });
  arrives({ ...elsewhere, tabId: 13, transitionQualifiers: ["forward_back"] });
  // That page can be music's too.
  opens("https://www.deezer.com/track/2", { tabId: 14 });
  arrives({ ...elsewhere, url: "https://open.spotify.com/", tabId: 14, transitionQualifiers: ["forward_back"] });
  // Only a tab still at the link goes where it says: a page inside it that goes elsewhere, or a consent it sends to first, is no matter.
  opens("https://www.deezer.com/track/2", { tabId: 12 });
  opens("https://example.com/", { tabId: 12, frameId: 3 });
  arrives({ ...elsewhere, tabId: 12, transitionQualifiers: ["server_redirect"] });
  // Going Back to the link itself is told of twice, and its lookup goes on.
  opens("https://www.deezer.com/track/2", { tabId: 15 });
  arrives({ ...elsewhere, url: "https://www.deezer.com/track/2", tabId: 15, transitionQualifiers: ["forward_back"] });
  arrives({ ...elsewhere, tabId: 15, frameId: 3, transitionQualifiers: ["forward_back"] });
  // One that leaves and comes back at once opens the link anew.
  opens("https://www.deezer.com/track/2", { tabId: 16 });
  opens("https://example.com/", { tabId: 16, after: 10 });
  opens("https://www.deezer.com/track/2", { tabId: 16, after: 20 });
  // A site can go to another of its items without loading a page. One that writes the link its own way, or asks who it is first, is
  // still at it, and so is one with a page inside it that goes elsewhere.
  const ALBUM = "https://www.deezer.com/us/album/2";
  const stays: [string, number][] = [["https://www.deezer.com/us/track/2?utm_source=x", 0], ["https://www.deezer.com/login", 0], [ALBUM, 3]];
  for (const [at, [url, frameId]] of ([["https://www.deezer.com/us/track/1", 0], [ALBUM, 0], ...stays] as [string, number][]).entries()) {
    opens("https://www.deezer.com/track/2", { tabId: 20 + at });
    moves({ frameId, tabId: 20 + at, url });
  }
  moves({ frameId: 0, tabId: 30, url: ALBUM });
  // A short link says what it's to only by the page it comes to, there at once or once that knows who asks.
  const [ITS, OTHER, LOGIN] = ["https://www.deezer.com/us/track/2", "https://www.deezer.com/us/track/1", "https://www.deezer.com/login"];
  for (const [at, [page, ...then]] of [[ITS, OTHER], [LOGIN, ITS, OTHER], [ITS, ITS], [LOGIN, LOGIN, ITS, `${ITS}?utm_source=x`]].entries()) {
    opens("https://link.deezer.com/s/2", { tabId: 31 + at });
    arrives({ frameId: 0, tabId: 31 + at, url: String(page), timeStamp: 0, transitionQualifiers: ["server_redirect"] });
    for (const url of then) moves({ frameId: 0, tabId: 31 + at, url });
  }
  // One that its service moved to another number is still what was opened, and a login says nothing of a link that names its item.
  opens("https://www.deezer.com/track/2", { tabId: 35 });
  arrives({ ...elsewhere, url: "https://www.deezer.com/track/3", tabId: 35, transitionQualifiers: ["server_redirect"] });
  moves({ frameId: 0, tabId: 35, url: "https://www.deezer.com/us/track/3" });
  opens("https://www.deezer.com/track/2", { tabId: 36 });
  arrives({ ...elsewhere, url: LOGIN, tabId: 36, transitionQualifiers: ["server_redirect"] });
  moves({ frameId: 0, tabId: 36, url: OTHER });
  // One opened as the page before it goes elsewhere is another navigation.
  opens("https://www.deezer.com/track/2", { tabId: 37 });
  moves({ frameId: 0, tabId: 37, url: OTHER });
  opens("https://www.deezer.com/track/2", { tabId: 37 });
  await goes();
  answer(Response.json({ ...track, id: 2 }));
  await goes(...Array<string>(10).fill(FOUND));
  assert.deepEqual([12, 15, 16, 22, 23, 24, 33, 34, 35, 37].map((tab) => tabs[tab]), Array(10).fill(FOUND));
  assert.ok(known.asked.length > 0);
});
