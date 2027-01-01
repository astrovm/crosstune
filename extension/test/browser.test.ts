import assert from "node:assert/strict";
import { createServer, type IncomingMessage, type RequestListener } from "node:http";
import type { AddressInfo } from "node:net";
import { test, type TestContext } from "node:test";
import type { Sent } from "../core/pkg/core.js";
import { beginLook, browserWithKept, keepTab, send, sleep } from "../src/browser.ts";

/** A server on this computer, until the test ends. */
async function serving(t: TestContext, answer: RequestListener): Promise<string> {
  const server = createServer(answer);
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  t.after(() => {
    server.closeAllConnections();
    server.close();
  });
  return `http://127.0.0.1:${(server.address() as AddressInfo).port}/`;
}

const asking = (url: string, change: Partial<Sent> = {}) => ({ url, headers: [], maxBytes: 1_000, ...change }) as Sent;

test("an answer comes whole: its status, its headers, its text and where it came from", async (t) => {
  const url = await serving(t, ({ url: path }, response) => {
    if (path === "/moved") response.writeHead(302, { location: "/here" }).end();
    else response.writeHead(503, { "retry-after": "3" }).end("más");
  });
  const { status, url: from, headers, body } = await send(asking(`${url}moved`)).done;
  assert.deepEqual([status, from, body], [503, `${url}here`, "más"]);
  assert.equal(headers[headers.indexOf("retry-after") + 1], "3");
  assert.equal(headers.length % 2, 0);
});

test("a body is sent as what it is, with no cookies and without the headers a browser says itself", async (t) => {
  const seen: IncomingMessage[] = [];
  let text = "";
  const url = await serving(t, (request, response) => {
    seen.push(request);
    request.setEncoding("utf8").on("data", (part: string) => (text += part)).on("end", () => response.end());
  });
  const headers = ["User-Agent", "Phone", "Referer", "https://example.com/", "Sec-Fetch-Mode", "navigate", "X-Key", "1", "X-Last"];
  await send(asking(url, { headers })).done;
  await send(asking(url, { json: '{"a":1}' })).done;
  await send(asking(url, { form: "q=1" })).done;
  assert.deepEqual(seen.map(({ method }) => method), ["GET", "POST", "POST"]);
  assert.deepEqual(seen.map((request) => request.headers["content-type"]), [undefined, "application/json; charset=utf-8", "application/x-www-form-urlencoded"]);
  assert.equal(text, '{"a":1}q=1');
  assert.equal(seen[0]?.headers["x-key"], "1");
  assert.equal(seen[0]?.headers["x-last"], "");
  assert.notEqual(seen[0]?.headers["user-agent"], "Phone");
  assert.equal(seen[0]?.headers.referer, undefined);
});

test("text is read whole wherever it's cut, and an answer can have none", async (t) => {
  const parts = [new Uint8Array([0x6d, 0xc3]), new Uint8Array([0xa1, 0x73])];
  const answers = [new Response(new ReadableStream({ pull: (to) => (parts.length > 0 ? to.enqueue(parts.shift()) : to.close()) })), new Response(null, { status: 204 })];
  t.mock.method(globalThis, "fetch", async () => answers.shift());
  assert.equal((await send(asking("https://example.com/cut")).done).body, "más");
  assert.equal((await send(asking("https://example.com/none")).done).body, "");
});

test("nothing is kept outside a look, where nobody lets go of it", async (t) => {
  // The background page never looks for words.
  const anew: string = "../src/browser.ts?anew";
  const browser = (await import(anew)) as typeof import("../src/browser.ts");
  const asked = t.mock.method(globalThis, "fetch", async () => new Response(`${asked.mock.callCount()}`));
  const saying = async () => (await browser.send(asking("https://example.com/a")).done).body;
  assert.equal(await saying(), "0");
  browser.beginLook(false);
  assert.equal(await saying(), "1");
  browser.beginLook(false);
  assert.equal(await saying(), "1");
});

test("another look for a song's words asks nothing that was answered twice", async (t) => {
  let status = 200;
  const asked = t.mock.method(globalThis, "fetch", async () => new Response(`${asked.mock.callCount()}`, { status }));
  const saying = async (change: Partial<Sent> = {}) => (await send(asking("https://example.com/a", change)).done).body;
  // Outside a look, each is asked.
  assert.deepEqual([await saying(), await saying()], ["0", "1"]);
  beginLook(true);
  // Asked again in the same look, what it said was no good.
  assert.deepEqual([await saying(), await saying()], ["2", "3"]);
  beginLook(false);
  assert.deepEqual([await saying(), await saying()], ["3", "4"]);
  beginLook(false);
  assert.deepEqual([await saying({ json: "{}" }), await saying({ form: "q=1" }), await saying()], ["5", "6", "4"]);
  // A failure is no answer.
  status = 503;
  assert.deepEqual([await saying({ form: "q=2" })], ["7"]);
  beginLook(false);
  assert.deepEqual([await saying({ form: "q=2" }), await saying({ form: "q=1" })], ["8", "6"]);
  // Given up, there's nothing under way to stop.
  beginLook(false);
  const known = send(asking("https://example.com/a"));
  known.cancel();
  assert.equal((await known.done).body, "4");
  beginLook(true);
  assert.equal(await saying(), "9");
});

test("MusicBrainz is told who asks, as it wants", async (t) => {
  const asked = t.mock.method(globalThis, "fetch", async (_url: string, _init?: RequestInit) => new Response("{}"));
  const headers = ["User-Agent", "Crosstune/1.2.3 (https://example.com)", "Accept", "application/json"];
  const others = ["X-From", "Another Crosstune/9", ...headers, "Sec-Fetch-Mode", "navigate", "X-Accept", "1", "Accept-Version", "2"];
  await send(asking("https://musicbrainz.org/ws/2/recording?query=arid%3A1%20AND%20isrc%3A*&fmt=json", { headers })).done;
  const [url, init] = asked.mock.calls[0]?.arguments as unknown as [string, RequestInit];
  // Chrome sends its own User-Agent, so the address says it too, and asks the same.
  assert.deepEqual([...new URL(url).searchParams], [["query", "arid:1 AND isrc:*"], ["fmt", "json"], ["client", "crosstune.extension-1.2.3"]]);
  assert.deepEqual(init.headers, [["User-Agent", "Crosstune/1.2.3 (https://example.com)"], ["Accept", "application/json"]]);
  assert.equal(init.credentials, "omit");
  // Nobody else is told.
  await send(asking("https://api.deezer.com/track/1?q=a%20b", { headers })).done;
  const [other, plain] = asked.mock.calls[1]?.arguments as unknown as [string, RequestInit];
  assert.deepEqual([other, plain.headers], ["https://api.deezer.com/track/1?q=a%20b", []]);
  // Only what a browser says itself is left out, by its whole name.
  await send(asking("https://api.deezer.com/track/2", { headers: others })).done;
  assert.deepEqual(asked.mock.calls[2]?.arguments[1]?.headers, [["X-From", "Another Crosstune/9"], ["X-Accept", "1"], ["Accept-Version", "2"]]);
  await send(asking("https://musicbrainz.org/ws/2/", { headers: others })).done;
  assert.equal(String(asked.mock.calls[3]?.arguments[0]), "https://musicbrainz.org/ws/2/?client=crosstune.extension-1.2.3");
  await send(asking("https://musicbrainz.org/")).done;
  assert.equal(String(asked.mock.calls[4]?.arguments[0]), "https://musicbrainz.org/?client=crosstune.extension-unknown");
});

test("an answer longer than it may be, one given up on and no answer are no answer", async (t) => {
  const url = await serving(t, ({ url: path }, response) => {
    if (path !== "/never") response.end("x".repeat(1_001));
  });
  await assert.rejects(send(asking(url)).done, /Too long/);
  assert.equal((await send(asking(url, { maxBytes: 1_001 })).done).body.length, 1_001);
  const { done, cancel } = send(asking(`${url}never`));
  cancel();
  await assert.rejects(done, { name: "AbortError" });
  await assert.rejects(send(asking("http://127.0.0.1:1/")).done, TypeError);
});

test("a site has five seconds to answer", async (t) => {
  const limit = t.mock.method(AbortSignal, "timeout", () => AbortSignal.abort(new DOMException("Late", "TimeoutError")));
  await assert.rejects(send(asking("https://example.com/")).done, { name: "TimeoutError" });
  assert.deepEqual(limit.mock.calls[0]?.arguments, [5_000]);
});

test("a wait ends in time, and one given up on leaves no timer", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let ended = 0;
  const [first, second] = [sleep(100), sleep(100)];
  void first.done.then(() => ended++);
  void second.done.then(() => ended++);
  second.cancel();
  t.mock.timers.tick(99);
  await Promise.resolve();
  assert.equal(ended, 0);
  t.mock.timers.tick(1);
  await first.done;
  assert.equal(ended, 1);
});

test("what the core finds is kept for the session, apart from the tabs' songs", async () => {
  const stored: Record<string, unknown> = { "tab:1": { title: "Song" }, "core:lyrics.json": "[1]", "core:broken": 7 };
  const chrome = {
    storage: { session: { get: async () => ({ ...stored }), set: async (entry: object) => void Object.assign(stored, entry) } },
    i18n: { detectLanguage: async (text: string) => ({ isReliable: true, languages: [{ language: text, percentage: 100 }] }) },
  };
  Object.assign(globalThis, { chrome });
  const browser = await browserWithKept();
  assert.equal(browser.read("lyrics.json"), "[1]");
  assert.equal(browser.read("broken"), undefined);
  assert.equal(browser.read("tab:1"), undefined);
  browser.write("songs.json", "[2]");
  assert.equal(stored["core:songs.json"], "[2]");
  chrome.storage.session.set = async () => { throw new Error("No room"); };
  browser.write("songs.json", "[3]");
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(stored["core:songs.json"], "[2]");
  assert.match(browser.nonce(), /^[0-9a-f]{32}$/);
  for (const onLine of [true, false]) {
    Object.defineProperty(globalThis, "navigator", { value: { onLine }, configurable: true });
    assert.equal(browser.isOffline(), !onLine);
  }
  assert.equal((await browser.detectLanguage("es")).languages[0]?.language, "es");
});

test("what a tab plays is kept, with what was found for earlier songs gone when there's no room", async () => {
  let stored: Record<string, unknown> = { "core:lyrics.json": "[]", "core:songs.json": "[]", "tab:1": { title: "One" } };
  let room = 4;
  const session = {
    get: async () => ({ ...stored }),
    set: async (entry: object) => {
      const next = { ...stored, ...entry };
      if (Object.keys(next).length > room) throw new Error("Session storage quota bytes exceeded");
      stored = next;
    },
    remove: async (keys: string[]) => { for (const key of keys) delete stored[key]; },
  };
  Object.assign(globalThis, { chrome: { storage: { session } } });
  const isStill = () => true;
  await keepTab({ "tab:2": { title: "Two" } }, isStill);
  assert.deepEqual(Object.keys(stored), ["core:lyrics.json", "core:songs.json", "tab:1", "tab:2"]);
  await keepTab({ "tab:3": { title: "Three" } }, isStill);
  assert.deepEqual(stored, { "tab:1": { title: "One" }, "tab:2": { title: "Two" }, "tab:3": { title: "Three" } });
  room = 1;
  await assert.rejects(keepTab({ "tab:4": { title: "Four" } }, isStill), /quota/);
});
