// What the panel has from the browser around it.

import assert from "node:assert/strict";
import { test } from "node:test";
import { host, type Layers } from "../src/host.ts";
import { HOST_PERMISSIONS } from "../src/hosts.ts";
import { chosenOf } from "./support.ts";

test("the panel asks the browser for its words, its leave and what plays", async () => {
  const asked: unknown[] = [];
  const kept: Record<string, unknown> = {};
  const session = { "tab:1": { title: "Song" }, "core:lyrics.json": "[]" };
  Object.assign(globalThis, {
    chrome: {
      i18n: { getMessage: (key: string) => `${key}!`, getUILanguage: () => "es-AR" },
      permissions: {
        contains: async (leave: object) => { asked.push(["contains", leave]); return false; },
        request: async (leave: object) => { asked.push(["request", leave]); return true; },
      },
      runtime: { openOptionsPage: async () => void asked.push("options") },
      tabs: {
        query: async (filter: object) => { asked.push(["query", filter]); return [{ id: 1 }, {}, { id: 2 }]; },
        sendMessage: async (id: number, message: object) => { asked.push([id, message]); return null; },
      },
      storage: {
        local: { get: async (defaults: object) => chosenOf(defaults, kept), set: async (change: object) => void Object.assign(kept, change) },
        session: { get: async (keys: string[]) => { asked.push(["get", keys]); return session; } },
      },
    },
  });
  assert.deepEqual([host.message("lyricsNone"), host.language()], ["lyricsNone!", "es-AR"]);
  assert.deepEqual([await host.access(), await host.requestAccess()], [false, true]);
  assert.deepEqual(asked.splice(0), [["contains", { origins: HOST_PERMISSIONS }], ["request", { origins: HOST_PERMISSIONS }]]);
  assert.deepEqual(await host.songs(), [{ title: "Song" }]);
  assert.equal(await host.position(2), null);
  host.openSettings();
  assert.deepEqual(asked, [["query", {}], ["get", ["tab:1", "tab:2"]], [2, { type: "crosstune-position" }], "options"]);
  // Off until someone turns them on, and only by a yes.
  assert.deepEqual(await host.layers(), { readings: false, latin: false, translate: false });
  host.saveLayers({ latin: true });
  assert.deepEqual([kept, await host.layers()], [{ latin: true }, { readings: false, latin: true, translate: false }]);
  Object.assign(kept, { readings: true, latin: "yes", translate: true });
  assert.deepEqual(await host.layers(), { readings: true, latin: false, translate: true });
});

test("the panel is told of what plays, and of the layers turned on elsewhere, and of nothing else", () => {
  type Changes = Record<string, { newValue?: unknown }>;
  const told: ((changes: Changes, area: string) => void)[] = [];
  const tell = (changes: Changes, area: string) => told.forEach((one) => one(changes, area));
  Object.assign(globalThis, { chrome: { storage: { onChanged: { addListener: (one: typeof tell) => void told.push(one) } } } });
  let songs = 0;
  const layers: Partial<Layers>[] = [];
  host.onSongs(() => songs++);
  host.onLayers((change) => void layers.push(change));
  tell({ "core:lyrics.json": {}, "tab:1": {} }, "session");
  assert.equal(songs, 1);
  tell({ "core:lyrics.json": {} }, "session");
  tell({ "tab:1": {} }, "local");
  tell({ latin: { newValue: true } }, "session");
  assert.deepEqual([songs, layers], [1, []]);
  tell({ latin: { newValue: true }, service: { newValue: "tidal" } }, "local");
  tell({ latin: { newValue: false }, translate: { newValue: true } }, "local");
  tell({ translate: {} }, "local");
  tell({ readings: { newValue: true } }, "local");
  assert.deepEqual([songs, layers], [1, [{ latin: true }, { latin: false, translate: true }, { translate: false }, { readings: true }]]);
});

test("the panel is told when its leave changes, where the browser says so", () => {
  const listening: string[] = [];
  const event = (name: string) => ({ addListener: (told: () => void) => { listening.push(name); told(); } });
  let told = 0;
  Object.assign(globalThis, { chrome: { permissions: { onAdded: event("added"), onRemoved: event("removed") } } });
  host.onAccess(() => told++);
  assert.deepEqual([listening, told], [["added", "removed"], 2]);
  Object.assign(globalThis, { chrome: { permissions: {} } });
  host.onAccess(() => told++);
  assert.equal(told, 2);
});
