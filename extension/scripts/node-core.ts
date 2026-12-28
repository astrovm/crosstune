// The shared core in Node, for the scripts and the tests: it asks the web as the extension does, and keeps nothing.

import { readFileSync } from "node:fs";
import { Core, initSync, type Browser, type Destination } from "../core/pkg/core.js";
import { send, sleep } from "../src/browser.ts";

export * from "../core/pkg/core.js";

initSync({ module: readFileSync(new URL("../core/pkg/core_bg.wasm", import.meta.url)) });

/** Longer than the extension gives a whole link. Each service still has only as long as the core waits for it. */
const PATIENCE_MS = 30_000;

/** `change` is what stands in for the browser's own. */
export function coreInNode(country = "", change: Partial<Browser> = {}): Core {
  const browser: Browser = {
    send,
    sleep,
    nonce: () => crypto.randomUUID().replaceAll("-", ""),
    detectLanguage: async () => ({ isReliable: false, languages: [] }),
    isOffline: () => false,
    read: () => undefined,
    write: () => {},
    ...change,
  };
  return new Core(browser, country, "script");
}

/** Where a link goes, asked anew each time: the core remembers what a service didn't have. */
export function redirected(url: string, service: string, country = "", change: Partial<Browser> = {}): Promise<Destination | undefined> {
  return coreInNode(country, change).redirect(url, service, PATIENCE_MS);
}
