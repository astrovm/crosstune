// A fake internet for the tests: each request is answered from a table, with the answers the
// services really gave (trimmed, in fixtures/). A request nobody planned for fails the test.

import { readFileSync } from "node:fs";
import { Unreachable, type Fetcher, type Init, type Reply } from "../src/http.ts";

export function fixture(name: string): string {
  return readFileSync(new URL(`./fixtures/${name}`, import.meta.url), "utf8");
}

export type Answer = string | { status?: number; url?: string; text?: string; retryAfter?: string } | "unreachable";

/** An answer, or what gives one for a request: at once, or later, as a slow service does. */
export type Answered = Answer | ((url: string, init: Init | undefined) => Answer | Promise<Answer>);

type Route = [match: string | RegExp, answer: Answered];

/** A request given up on, as the browser's fetch is once its signal says so. */
function givenUp(signal: AbortSignal): Promise<never> {
  return new Promise((_resolve, reject) => {
    const stop = (): void => reject(new Unreachable("given up"));
    if (signal.aborted) stop();
    else signal.addEventListener("abort", stop, { once: true });
  });
}

export interface Internet {
  fetch: Fetcher;
  /** Every URL asked, in order. */
  asked: string[];
}

export function internet(routes: Route[]): Internet {
  const asked: string[] = [];
  const fetch: Fetcher = async (url, init) => {
    asked.push(url);
    const route = routes.find(([match]) => (typeof match === "string" ? url.startsWith(match) : match.test(url)));
    if (route === undefined) throw new Error(`Unplanned request: ${url}`);
    const answering = Promise.resolve(typeof route[1] === "function" ? route[1](url, init) : route[1]);
    const answer = await (init?.signal === undefined ? answering : Promise.race([answering, givenUp(init.signal)]));
    if (answer === "unreachable") throw new Unreachable("offline");
    const given = typeof answer === "string" ? { text: answer } : answer;
    const status = given.status ?? 200;
    const reply: Reply = { status, ok: status >= 200 && status < 300, url: given.url ?? url, text: given.text ?? "" };
    if (given.retryAfter !== undefined) reply.retryAfter = given.retryAfter;
    return reply;
  };
  return { fetch, asked };
}

/** A Spotify embed page, which is where the extension reads what a Spotify link is. */
export function spotifyEmbed(name: string, artist: string, durationMs?: number): string {
  return embedOf({ type: "track", name, artists: [{ name: artist }], ...(durationMs === undefined ? {} : { duration: durationMs }) });
}

/** Spotify's embed page of an album: it says the artist under the name. */
export function spotifyAlbumEmbed(name: string, artist: string): string {
  return embedOf({ type: "album", name, subtitle: artist });
}

export function embedOf(entity: object): string {
  const data = JSON.stringify({ props: { pageProps: { state: { data: { entity } } } } });
  return `<!doctype html><html><body><script id="__NEXT_DATA__" type="application/json">${data}</script></body></html>`;
}
