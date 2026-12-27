// What the browser does for the shared core: it asks the web, keeps what was found, and tells which
// language a text is in. Nothing here is ours: no account, no cookies, and nothing is sent but what the
// site itself is asked.

import type { Asked, Browser, Reply, Sent } from "../core/pkg/core.js";

/** A site that hasn't answered by then won't. */
const PATIENCE_MS = 5_000;

/**
 * What a browser says of itself, in its own way. A site that isn't the extension's to read would first be asked
 * whether it takes them, and most don't. MusicBrainz asks each app to say who it is, and does.
 */
const BROWSERS_OWN = /^(user-agent|referer|accept|accept-language|upgrade-insecure-requests|sec-.*)$/i;
const TOLD_WHO_ASKS = "musicbrainz.org";


/** The version in how the core says who asks, "Crosstune/1.2.3 (https://…)". */
const VERSION = /^Crosstune\/(\S+)/m;

const isTold = (url: URL): boolean => url.hostname === TOLD_WHO_ASKS;

/**
 * Where it's sent. Firefox says who asks as it's told to; Chrome sends its own User-Agent all the same (Chrome 161, 2026-12-26), so
 * the address names the extension too, the way MusicBrainz has a client do so.
 */
function addressOf(sent: Sent): string {
  const url = new URL(sent.url);
  if (!isTold(url)) return sent.url;
  const [, version = "unknown"] = VERSION.exec(sent.headers.join("\n")) ?? [];
  url.searchParams.set("client", `crosstune.extension-${version}`);
  return url.href;
}

/** Headers as the core lists them, each one's name and then its value. */
function named(list: readonly string[]): [string, string][] {
  return list.flatMap((name, at): [string, string][] => (at % 2 === 0 ? [[name, list[at + 1] ?? ""]] : []));
}

function headersOf(sent: Sent): [string, string][] {
  const own = isTold(new URL(sent.url));
  const headers = named(sent.headers).filter(([name]) => own || !BROWSERS_OWN.test(name));
  if (sent.json !== undefined) return [...headers, ["content-type", "application/json; charset=utf-8"]];
  if (sent.form !== undefined) return [...headers, ["content-type", "application/x-www-form-urlencoded"]];
  return headers;
}

/** An answer's text, or a failure once it's longer than it may be. */
async function textOf(response: Response, maxBytes: number): Promise<string> {
  const reader = response.body?.getReader();
  if (reader === undefined) return "";
  const decoder = new TextDecoder();
  let text = "";
  for (let bytes = 0; ; ) {
    const { done, value } = await reader.read();
    if (done) return text + decoder.decode();
    bytes += value.length;
    if (bytes > maxBytes) {
      await reader.cancel();
      throw new Error("Too long");
    }
    text += decoder.decode(value, { stream: true });
  }
}

/** What the sites said while looking for the words of the song that plays, and in which look, so another look asks nothing twice. */
const said = new Map<string, { reply: Reply; look: number }>();
let looks = 0;

/** Begins a look for words. One that isn't `isAnew` starts from what the sites said in those before, as more is known of the song. */
export function beginLook(isAnew: boolean): void {
  if (isAnew) said.clear();
  looks++;
}

export function send(sent: Sent): Asked<Reply> {
  const asked = JSON.stringify([sent.url, sent.json, sent.form]);
  const known = said.get(asked);
  // Asked again in one look, what it said was no good.
  if (known !== undefined && known.look < looks) {
    known.look = looks;
    return { done: Promise.resolve(known.reply), cancel: () => {} };
  }
  const given = new AbortController();
  const answer = async (): Promise<Reply> => {
    const body = sent.json ?? sent.form;
    const maxBytes = sent.maxBytes;
    const response = await fetch(addressOf(sent), {
      method: body === undefined ? "GET" : "POST",
      headers: headersOf(sent),
      ...(body === undefined ? {} : { body }),
      credentials: "omit",
      signal: AbortSignal.any([given.signal, AbortSignal.timeout(PATIENCE_MS)]),
    });
    const reply = { status: response.status, url: response.url, headers: [...response.headers].flat(), body: await textOf(response, maxBytes) };
    // What a site doesn't have now it won't have for the same song in a moment.
    if (looks > 0 && (response.ok || response.status === 404)) said.set(asked, { reply, look: looks });
    return reply;
  };
  return { done: answer(), cancel: () => given.abort() };
}

export function sleep(ms: number): Asked<void> {
  const { promise, resolve } = Promise.withResolvers<void>();
  const timer = setTimeout(resolve, ms);
  return { done: promise, cancel: () => clearTimeout(timer) };
}

/** What was found is kept only until the browser closes, beside the tabs' songs, each kind under a key of its own. */
const KEPT = "core:";

/** The browser as the core asks it, with what was found before. */
export async function browserWithKept(): Promise<Browser> {
  const kept = await chrome.storage.session.get(null);
  return {
    send,
    sleep,
    nonce: () => crypto.randomUUID().replaceAll("-", ""),
    detectLanguage: (text) => chrome.i18n.detectLanguage(text),
    read: (name) => {
      const text: unknown = kept[KEPT + name];
      return typeof text === "string" ? text : undefined;
    },
    // Without room for it, it's looked up again.
    write: (name, text) => void chrome.storage.session.set({ [KEPT + name]: text }).catch(() => {}),
    isOffline: () => !navigator.onLine,
  };
}

/**
 * Keeps something of a tab, as what it plays. With no room left for it, what was found for earlier songs goes, and is looked up
 * again. `isStill` is whether it's still so of the tab by then.
 */
export async function keepTab(playing: Record<string, unknown>, isStill: () => boolean): Promise<void> {
  try {
    await chrome.storage.session.set(playing);
  } catch {
    const kept = Object.keys(await chrome.storage.session.get(null));
    await chrome.storage.session.remove(kept.filter((key) => key.startsWith(KEPT)));
    if (isStill()) await chrome.storage.session.set(playing);
  }
}
