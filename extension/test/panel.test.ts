import assert from "node:assert/strict";
import { test } from "node:test";
import { GOOGLE_URL } from "../src/translation.ts";

class ElementStub extends EventTarget {
  children: ElementStub[] = [];
  textContent = "";
  dataset = {};
  hidden = false;
  setAttribute() {}
  removeAttribute() {}
  toggleAttribute() {}
  querySelectorAll() { return []; }
  replaceChildren(...nodes: ElementStub[]) { this.children = nodes; }
  append(node: ElementStub) { this.children.push(node); }
}

test("the panel retries offline translations and restores repeated, skipped and unchanged lines", async (t) => {
  const words = new ElementStub();
  const problem = new ElementStub();
  const window = new EventTarget();
  const connection = { onLine: true };
  const english = "Dance with me tonight under the stars, my love";
  const lines = ["Baila conmigo", english, "Madrid", "Otra vez", "Baila conmigo"];
  const sent: string[][] = [];
  Object.assign(globalThis, {
    window,
    document: {
      documentElement: {}, querySelectorAll: () => [], querySelector: () => new ElementStub(),
      createElement: () => new ElementStub(),
      getElementById: (id: string) => id === "words" ? words : id === "translate-problem" ? problem : new ElementStub(),
    },
    chrome: {
      // This installation has the original permissions but no Amazon Music access.
      permissions: { contains: async ({ origins }: { origins: string[] }) => !origins.includes("https://music.amazon.com/*") },
      storage: {
        local: { get: async () => ({ translate: true }) },
        session: { get: async () => ({ "tab:1": { title: "Song", artist: "Band" } }) },
        onChanged: { addListener() {} },
      },
      i18n: {
        getUILanguage: () => "en-US", getMessage: (key: string) => key,
        detectLanguage: async (text: string) => ({ isReliable: true, languages: [{ language: text === english ? "en" : "es", percentage: 100 }] }),
      },
    },
  });
  Object.defineProperty(globalThis, "navigator", { value: connection, configurable: true });
  t.mock.timers.enable({ apis: ["setInterval"] });
  t.mock.method(globalThis, "fetch", async (url: string, init: RequestInit) => {
    if (url.startsWith("https://lrclib.net/")) {
      return Response.json([{ trackName: "Song", artistName: "Band", syncedLyrics: lines.map((line, i) => `[00:0${i}.00]${line}`).join("\n") }]);
    }
    if (url.startsWith(GOOGLE_URL)) {
      sent.push(new URLSearchParams(String(init.body)).getAll("q"));
      if (sent.length > 1) return Response.json([["Dance with me", "es"], ["Madrid", "es"], ["Again", "es"]]);
    }
    connection.onLine = false;
    throw new Error("Offline");
  });

  await import("../src/panel.ts");
  await t.waitFor(() => assert.equal(problem.textContent, "lyricsOffline"));
  assert.deepEqual(words.children.map((line) => line.children.length), [0, 0, 0, 0, 0]);
  connection.onLine = true;
  window.dispatchEvent(new Event("online"));
  await t.waitFor(() => assert.equal(words.children[0]?.children.length, 1));
  const unique = ["Baila conmigo", "Madrid", "Otra vez"];
  assert.deepEqual(sent, [unique, unique]);
  assert.deepEqual(words.children.map((line) => line.children.map((layer) => layer.textContent)), [
    ["Dance with me"], [], [], ["Again"], ["Dance with me"],
  ]);
});
