// The files Japanese is read from, which the extension ships beside the core: the dictionary that ../core/dictionaries.sh
// fetches, and the lists the Android app reads too.

import { fileURLToPath } from "node:url";

const DICTIONARY = new URL("../../core/dictionaries/ipadic/", import.meta.url);
const LISTS = new URL("../../app/src/main/resources/com/astrovm/crosstune/", import.meta.url);

/** Where in the repository the core's file `name` is. */
export function japaneseFile(name: string): string {
  return fileURLToPath(new URL(name, name.endsWith(".txt") ? LISTS : DICTIONARY));
}
