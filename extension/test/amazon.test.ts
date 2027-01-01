import assert from "node:assert/strict";
import { test } from "node:test";
import { HOST_PERMISSIONS } from "../src/hosts.ts";
import { settled, urlOf, web } from "./support.ts";

const amazon = "https://music.amazon.com/*";

test("install and update register a single player scoped to Amazon Music", async (t) => {
  const installed: (() => Promise<void>)[] = [];
  const event = { addListener() {} };
  type Report = { type: string; song?: { title: string; artist: string; playing: boolean } | null };
  type Sender = { id: string; tab: { id: number }; url?: string };
  let receive = (_report: Report, _sender: Sender) => {};
  let navigate = (_detail: { frameId: number; tabId: number; transitionQualifiers: string[] }) => {};
  type Move = { frameId: number; tabId: number; url: string; timeStamp: number };
  const leaves: ((_move: Move) => void)[] = [];
  let moves = (_move: Move) => {};
  const sentAway: unknown[] = [];
  let removeTab = (_id: number) => {};
  let revoked = async (_access: chrome.permissions.Permissions) => {};
  const stored: Record<string, { title: string }> = {};
  const stopped: unknown[] = [];
  const openTabs: { id?: number }[] = [{ id: 3 }];
  let allowed = true;
  let closed = false;
  const scripts: chrome.scripting.RegisteredContentScript[] = [];
  Object.assign(globalThis, {
    chrome: {
      runtime: {
        id: "extension",
        onInstalled: { addListener: (listener: () => Promise<void>) => installed.push(listener) },
        onMessage: { addListener: (fn: typeof receive) => { receive = fn; } },
      },
      storage: { session: {
        get: async () => ({ ...stored }),
        set: async (entry: typeof stored) => { Object.assign(stored, entry); },
        remove: async (keys: string | string[]) => { for (const key of [keys].flat()) delete stored[key]; },
      }, local: { get: async () => ({}) } },
      permissions: {
        contains: async (request: chrome.permissions.Permissions) => {
          assert.deepEqual(request, { origins: [amazon] });
          return allowed;
        },
        onRemoved: { addListener: (fn: typeof revoked) => { revoked = fn; } },
      },
      webNavigation: {
        onBeforeNavigate: { addListener: (fn: typeof moves) => void leaves.push(fn) }, onHistoryStateUpdated: { addListener: (fn: typeof moves) => { moves = fn; } },
        onCommitted: { addListener: (fn: typeof navigate) => { navigate = fn; } },
      },
      tabs: {
        onRemoved: { addListener: (fn: typeof removeTab) => { removeTab = fn; } }, query: async (filter: chrome.tabs.QueryInfo) => filter.url ? [] : openTabs,
        update: async (...asked: unknown[]) => void sentAway.push(asked),
        sendMessage: async (id: number, message: object) => {
          if (closed) throw new Error("Already closed");
          stopped.push([id, message]);
        },
      },
      sidePanel: { setPanelBehavior() {} },
      scripting: {
        async getRegisteredContentScripts(filter: chrome.scripting.ContentScriptFilter) {
          assert.deepEqual(filter, { ids: ["amazon-music"] });
          return scripts;
        },
        async registerContentScripts(additions: chrome.scripting.RegisteredContentScript[]) {
          scripts.push(...additions);
        },
      },
    },
  });
  await import("../src/background.ts");
  for (const listener of installed) await listener();
  for (const listener of installed) await listener();
  assert.deepEqual(scripts, [{ id: "amazon-music", matches: [amazon], js: ["content.js"] }]);
  const player = { title: "North Pier", artist: "Ana", playing: true };
  const amazonTab = { id: "extension", tab: { id: 3 }, url: "https://music.amazon.com/albums/test" };
  const otherTab = { ...amazonTab, tab: { id: 4 }, url: "https://music.youtube.com/" };
  const report = { type: "crosstune-song", song: player };

  await t.test("a tab stays where it is when the core can't start", async () => {
    const link = { frameId: 0, tabId: 9, url: "https://open.spotify.com/track/1", timeStamp: 1 };
    for (const leave of leaves) leave(link);
    moves({ ...link, url: "https://open.spotify.com/track/2" });
    await settled();
    assert.deepEqual(sentAway, []);
  });

  await t.test("revoking Amazon access clears only its sessions and rejects later reports", async () => {
    receive(report, amazonTab);
    receive(report, otherTab);
    await t.waitFor(() => assert.equal(stored["tab:3"]?.title, "North Pier"));
    assert.equal(stored["tab:4"]?.title, "North Pier");
    await revoked({});
    await revoked({ origins: ["https://music.youtube.com/*"] });
    assert.equal(stored["tab:3"]?.title, "North Pier");
    assert.deepEqual(stopped, []);
    allowed = false;
    await revoked({ origins: [amazon] });
    assert.equal(stored["tab:3"], undefined);
    assert.deepEqual(stopped, [[3, { type: "crosstune-stop-amazon" }]]);
    receive({ type: "crosstune-song", song: { ...player, title: "Sunset" } }, amazonTab);
    await new Promise<void>((resolve) => setImmediate(resolve));
    assert.equal(stored["tab:3"], undefined);
    assert.equal(stored["tab:4"]?.title, "North Pier");
    receive({ type: "crosstune-song", song: null }, otherTab);
    assert.deepEqual(stored, {});
    allowed = true;
    receive(report, amazonTab);
    await t.waitFor(() => assert.equal(stored["tab:3"]?.title, "North Pier"));
    closed = true;
    await revoked({ origins: [amazon] });
    assert.deepEqual(stored, {});
  });
  await t.test("revocation reaches idle players without a stored song or readable URL", async () => {
    closed = false;
    stopped.length = 0;
    openTabs.push({ id: 8 }, {});
    assert.deepEqual(stored, {});
    await revoked({ origins: [amazon] });
    assert.deepEqual(stopped, [3, 8].map((id) => [id, { type: "crosstune-stop-amazon" }]));
  });

  await t.test("a pending grant cannot publish a first song after revocation", async (check) => {
    let finish = (_granted: boolean) => {};
    const delayed = new Promise<boolean>((resolve) => { finish = resolve; });
    check.mock.method(chrome.permissions, "contains", () => delayed);
    receive(report, amazonTab);
    await revoked({ origins: [amazon] });
    finish(true);
    await new Promise<void>((resolve) => setImmediate(resolve));
    assert.deepEqual(stored, {});
  });

  await t.test("a permission check that ends lets the one after it end too", async (check) => {
    const answers: ((granted: boolean) => void)[] = [];
    check.mock.method(chrome.permissions, "contains", () => new Promise<boolean>((resolve) => void answers.push(resolve)));
    receive(report, amazonTab);
    receive({ ...report, song: { ...player, title: "Sunset" } }, amazonTab);
    for (const answer of answers) {
      answer(true);
      await new Promise<void>((resolve) => setImmediate(resolve));
    }
    assert.deepEqual([answers.length, stored["tab:3"]?.title], [2, "Sunset"]);
    removeTab(3);
  });

  await t.test("an unidentified page cannot publish a song and a missing song clears its tab", () => {
    receive(report, { id: "extension", tab: { id: 3 } });
    assert.deepEqual(stored, {});
    receive(report, otherTab);
    assert.equal(stored["tab:4"]?.title, "North Pier");
    receive({ type: "crosstune-song" }, otherTab);
    assert.deepEqual(stored, {});
  });

  await t.test("a settled permission check releases its tab entry", async (check) => {
    const released = check.mock.method(Map.prototype, "delete");
    const id = 971341;
    receive(report, { ...amazonTab, tab: { id } });
    await new Promise<void>((resolve) => setImmediate(resolve));
    assert.equal(stored["tab:" + id]?.title, "North Pier");
    assert.ok(released.mock.calls.some((call) => call.arguments[0] === id && call.result));
    removeTab(id);
  });

  await t.test("a song that waited for room is kept only if its tab still plays it", async (check) => {
    const settle = () => new Promise<void>((resolve) => setImmediate(resolve));
    const { set, remove } = chrome.storage.session;
    let isFull = true;
    let makeRoom = () => {};
    check.mock.method(chrome.storage.session, "set", async (entry: object) => {
      if (isFull) throw new Error("Session storage quota bytes exceeded");
      await set(entry);
    });
    check.mock.method(chrome.storage.session, "remove", async (keys: string | string[]) => {
      if (Array.isArray(keys)) await new Promise<void>((resolve) => { makeRoom = () => { isFull = false; resolve(); }; });
      await remove(keys as string);
    });
    const waits = async (sender: Sender, meanwhile: () => unknown) => {
      isFull = true;
      receive(report, sender);
      await settle();
      await meanwhile();
      makeRoom();
      await settle();
      const kept = Object.fromEntries(Object.entries(stored).map(([key, { title }]) => [key, title]));
      for (const { id } of [amazonTab.tab, otherTab.tab]) removeTab(id);
      return kept;
    };
    const kept = { "tab:3": "North Pier" };
    assert.deepEqual(await waits(amazonTab, () => {}), kept);
    assert.deepEqual(await waits(amazonTab, () => revoked({ origins: [amazon] })), {});
    assert.deepEqual(await waits(amazonTab, () => navigate({ frameId: 0, tabId: 3, transitionQualifiers: [] })), {});
    assert.deepEqual(await waits(otherTab, () => removeTab(4)), {});
    // Another site's song has nothing to do with Amazon's access.
    assert.deepEqual(await waits(otherTab, () => revoked({ origins: [amazon] })), { "tab:4": "North Pier" });
    const next = { ...report, song: { ...player, title: "Sunset" } };
    assert.deepEqual(await waits(otherTab, () => { isFull = false; receive(next, otherTab); }), { "tab:4": "Sunset" });
  });

  await t.test("an old permission check cannot restore a closed or replaced player", async () => {
    const settle = () => new Promise<void>((resolve) => setImmediate(resolve));
    receive(report, amazonTab);
    removeTab(3);
    await settle();
    assert.deepEqual(stored, {});
    receive(report, amazonTab);
    navigate({ frameId: 0, tabId: 3, transitionQualifiers: [] });
    await settle();
    assert.deepEqual(stored, {});
    receive(report, amazonTab);
    navigate({ frameId: 1, tabId: 3, transitionQualifiers: [] });
    await settle();
    assert.equal(stored["tab:3"]?.title, "North Pier");
    removeTab(3);
    assert.deepEqual(stored, {});
    receive(report, amazonTab);
    receive({ ...report, song: null }, amazonTab);
    await settle();
    assert.deepEqual(stored, {});
    receive(report, amazonTab);
    receive(report, { ...otherTab, tab: amazonTab.tab });
    await settle();
    await revoked({ origins: [amazon] });
    assert.equal(stored["tab:3"]?.title, "North Pier");
    removeTab(3);
    receive(report, amazonTab);
    await revoked({ origins: [amazon] });
    await settle();
    assert.deepEqual(stored, {});
  });
});

test("granting or declining Amazon Music leaves existing site access unchanged", async (t) => {
  class Control extends EventTarget {
    hidden = true;
    value = "";
    options: string[] = [];
    append({ name, id }: { name: string; id: string }) { this.options.push(`${id}: ${name}`); }
  }
  web(t);
  const controls = new Map<string, Control>();
  const control = (id: string) => {
    const node = controls.get(id) ?? new Control();
    controls.set(id, node);
    return node;
  };
  const requested: string[][] = [];
  const saved: object[] = [];
  let grant = false;
  Object.assign(globalThis, {
    Option: class {
      name: string;
      id: string;
      constructor(name: string, id: string) { [this.name, this.id] = [name, id]; }
    },
    document: { querySelectorAll: () => [], createElement: () => new Control(), getElementById: control },
    chrome: {
      runtime: { getURL: urlOf },
      storage: { local: { get: async () => ({ service: "gone" }), set: async (change: object) => void saved.push(change) } },
      permissions: {
        contains: async ({ origins }: { origins: string[] }) => !origins.includes(amazon),
        request: async ({ origins }: { origins: string[] }) => {
          requested.push(origins);
          return grant;
        },
      },
    },
  });
  await import("../src/options.ts");
  await t.waitFor(() => assert.equal(control("amazon").hidden, false));
  assert.equal(controls.get("access")?.hidden, true);
  assert.deepEqual(control("service").options, [
    "spotify: Spotify", "youtubemusic: YouTube Music", "youtube: YouTube", "applemusic: Apple Music",
    "deezer: Deezer", "tidal: TIDAL", "soundcloud: SoundCloud", "amazonmusic: Amazon Music",
  ]);
  // One that's no longer offered.
  assert.equal(control("service").value, "youtubemusic");
  control("service").value = "deezer";
  control("service").dispatchEvent(new Event("change"));
  assert.deepEqual(saved, [{ service: "deezer" }]);
  assert.equal(requested.length, 0);
  control("allow-amazon").dispatchEvent(new Event("click"));
  await Promise.resolve();
  assert.equal(control("amazon").hidden, false);
  grant = true;
  control("allow-amazon").dispatchEvent(new Event("click"));
  await t.waitFor(() => assert.equal(control("amazon").hidden, true));
  control("allow").dispatchEvent(new Event("click"));
  assert.deepEqual(requested, [[amazon], [amazon], HOST_PERMISSIONS]);
});
