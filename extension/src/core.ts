// The logic all of Crosstune's apps share, written in Rust in the repository's core/ folder and compiled
// for the browser. It names songs, reads links, finds a song elsewhere, and finds and translates its words.

import init, { Core, services } from "../core/pkg/core.js";
import { browserWithKept } from "./browser.ts";
import { DEFAULTS } from "./settings.ts";

export { beginLook } from "./browser.ts";
export { Song, fitsLength, isNoneOutdated, serviceOf, services, translatedInto, type Line, type Look, type Outcome, type Playing, type Sheet } from "../core/pkg/core.js";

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

/** Something asked of the core, until it's done or something else takes its place. */
export class Work {
  readonly #end = Promise.withResolvers<void>();
  /** Once it settles, the core stops. */
  readonly dropped = this.#end.promise;

  end(): void {
    this.#end.resolve();
  }
}
