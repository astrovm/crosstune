// The logic all of Crosstune's apps share, written in Rust in the repository's core/ folder and compiled
// for the browser. It names songs, reads links, finds a song elsewhere, and finds and translates its words.

import init, { Core, Japanese, services, type Readings, type Sheet } from "../core/pkg/core.js";
import { browserWithKept } from "./browser.ts";
import { DEFAULTS } from "./settings.ts";

export { beginLook } from "./browser.ts";
export { Showing, Song, fitsLength, linkOf, services, translatedInto, type Line, type Look, type Outcome, type Playing, type Readings, type Ruby, type Sheet } from "../core/pkg/core.js";

/** Loads the core, for what it knows without asking anyone. */
export async function load(): Promise<void> {
  await init({ module_or_path: chrome.runtime.getURL("core.wasm") });
}

/** `service` while links can open in it, or else the usual one. Asked once the core is loaded. */
export function offered(service: string): string {
  return services().some(({ id }) => id === service) ? service : DEFAULTS.service;
}

/** Two letters, or blank when `language` names no country. Read by hand: Chrome on Linux may say "en-US@posix", which `Intl` takes for no language at all. */
export function countryIn(language: string): string {
  return /^[a-z]{2,3}(?:-[a-z]{4})?-([a-z]{2})\b/i.exec(language)?.[1]?.toUpperCase() ?? "";
}

let made: Promise<Core> | undefined;

async function make(): Promise<Core> {
  const [browser] = await Promise.all([browserWithKept(), load()]);
  return new Core(browser, countryIn(navigator.language), chrome.runtime.getManifest().version);
}

/** What answers for songs and links, started the first time it's needed. */
export function theCore(): Promise<Core> {
  made ??= make().catch((error: unknown) => {
    made = undefined;
    throw error;
  });
  return made;
}

let japanese: Promise<Japanese | undefined> | undefined;

/** Opens the Japanese dictionary, far larger than all the rest, so only once there's a song to read with it. */
async function openJapanese(): Promise<Japanese> {
  const files = Japanese.files().map(async (name) => (await fetch(chrome.runtime.getURL(`japanese/${name}`))).arrayBuffer());
  const opened = Japanese.open((await Promise.all(files)).map((file) => new Uint8Array(file)));
  if (opened === undefined) throw new Error("The Japanese dictionary is damaged");
  return opened;
}

/** What helps read a song's lines, worked out here. A Japanese one has nothing when the dictionary can't be opened, which the next one tries again. */
export async function readingsOf(sheet: Sheet): Promise<Readings> {
  if (!sheet.isJapanese) return sheet.readings();
  japanese ??= openJapanese().catch(() => (japanese = undefined));
  return (await japanese)?.readings(sheet) ?? sheet.readings();
}

/** Something asked of the core, until it's done or something else takes its place. */
export class Work {
  readonly #end = Promise.withResolvers<void>();
  /** Once it settles, the core stops. */
  readonly dropped = this.#end.promise;

  end(): void {
    this.#end.resolve();
  }
}
