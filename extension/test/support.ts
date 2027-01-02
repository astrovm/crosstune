// A fake web for the tests: each request is answered from a table, and one nobody planned for is answered by a 404.

import { readFileSync } from "node:fs";
import type { TestContext } from "node:test";
import type { Playing } from "../core/pkg/core.js";
import { japaneseFile } from "../scripts/japanese.ts";

export function read(path: string): string {
  return readFileSync(new URL(`../${path}`, import.meta.url), "utf8");
}

export interface Asked {
  url: string;
  body: string;
}

/** What a server says to a request, at once or later. */
export type Answer = object | ((asked: Asked) => object | Response | Promise<Response>);

export interface Web {
  /** By the start of an address; the first that fits answers. */
  answers: Record<string, Answer>;
  /** What was asked, in order. */
  asked: Asked[];
  offline: boolean;
  /** Settles once the Japanese dictionary can be read, when it takes a while. */
  dictionary?: Promise<void>;
}

/** Where the fake browser has a file of the extension's. */
export const urlOf = (file: string): string => `chrome-extension://crosstune/${file}`;
const CORE_URL = urlOf("core.wasm");
const JAPANESE_URL = urlOf("japanese/");

/** Stands in for the browser's `fetch` until the test ends. */
export function web(t: TestContext, answers: Record<string, Answer> = {}): Web {
  const known: Web = { answers, asked: [], offline: false };
  t.mock.method(globalThis, "fetch", async (address: string | URL, init: RequestInit = {}) => {
    const url = String(address);
    if (url === CORE_URL) {
      const core = readFileSync(new URL("../core/pkg/core_bg.wasm", import.meta.url));
      return new Response(core, { headers: { "content-type": "application/wasm" } });
    }
    if (url.startsWith(JAPANESE_URL)) {
      await known.dictionary;
      return new Response(readFileSync(japaneseFile(url.slice(JAPANESE_URL.length))));
    }
    const asked = { url, body: String(init.body ?? "") };
    known.asked.push(asked);
    if (known.offline) throw new TypeError("Failed to fetch");
    const answer = Object.entries(known.answers).find(([start]) => url.startsWith(start))?.[1];
    if (answer === undefined) return new Response(null, { status: 404 });
    const { promise: given, reject: giveUp } = Promise.withResolvers<never>();
    init.signal?.addEventListener("abort", () => giveUp(init.signal?.reason), { once: true });
    const said = await Promise.race([typeof answer === "function" ? answer(asked) : answer, given]);
    return said instanceof Response ? said : Response.json(said);
  });
  return known;
}

/** The song most tests play, on a site that names it as it is. */
export const PLAYING: Playing = { host: "open.spotify.com", title: "Song", artist: "Band", album: "Album" };

export const LRCLIB = "https://lrclib.net/api/search";
export const GOOGLE = "https://clients5.google.com/translate_a/t";

/** What the browser gives of what was `chosen`: only what's asked for, with its default when it never was. */
export const chosenOf = (defaults: object, chosen: object): object =>
  Object.fromEntries(Object.entries({ ...defaults, ...chosen }).filter(([key]) => key in defaults));

/** What LRCLIB says of the song. */
export function sheetOf(words: { syncedLyrics?: string; plainLyrics?: string; instrumental?: boolean; duration?: number }): object {
  return { trackName: PLAYING.title, artistName: PLAYING.artist, ...words };
}

/** Everything under way that needs no more time to go by. */
export async function settled(): Promise<void> {
  for (let turn = 0; turn < 20; turn++) await new Promise<void>((resolve) => setImmediate(resolve));
}
