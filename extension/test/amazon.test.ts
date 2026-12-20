import assert from "node:assert/strict";
import { test } from "node:test";
import { HOST_PERMISSIONS } from "../src/hosts.ts";

const amazon = "https://music.amazon.com/*";

test("install and update register a single player scoped to Amazon Music", async () => {
  const installed: (() => Promise<void>)[] = [];
  const event = { addListener() {} };
  const scripts: chrome.scripting.RegisteredContentScript[] = [];
  Object.assign(globalThis, {
    chrome: {
      runtime: { onInstalled: { addListener: (listener: () => Promise<void>) => installed.push(listener) }, onMessage: event },
      webNavigation: { onBeforeNavigate: event, onCommitted: event },
      tabs: { onRemoved: event, query: async () => [] },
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
});

test("granting or declining Amazon Music leaves existing site access unchanged", async (t) => {
  class Control extends EventTarget {
    hidden = true;
    append() {}
  }
  const controls = new Map<string, Control>();
  const control = (id: string) => {
    const node = controls.get(id) ?? new Control();
    controls.set(id, node);
    return node;
  };
  const requested: string[][] = [];
  let grant = false;
  Object.assign(globalThis, {
    document: { querySelectorAll: () => [], createElement: () => new Control(), getElementById: control },
    chrome: {
      storage: { local: { get: async () => ({}) } },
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
