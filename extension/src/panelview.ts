// What the lyrics panel shows, apart from how it draws it.

import type { Outcome } from "./core.ts";

/** Two lengths this close are one recording's, as a site and its player may say it a little differently. */
const SAME_LENGTH_MS = 3_000;

/** Whether two lengths can be one recording's. One that isn't known can be any. */
export function fitsLength(a: number | undefined, b: number | undefined): boolean {
  return a === undefined || b === undefined || Math.abs(a - b) <= SAME_LENGTH_MS;
}

export type View = "access" | "noSong" | "offline" | "loading" | Outcome;

export interface ViewInput {
  /** Whether the browser lets the extension read the music sites: Firefox asks after installing. */
  access: boolean;
  online: boolean;
  hasSong: boolean;
  /** What the look for its words came to, or undefined while looking. */
  outcome: Outcome | undefined;
}

export function viewOf({ access, online, hasSong, outcome }: ViewInput): View {
  if (!access) return "access";
  if (!hasSong) return "noSong";
  if (!online && (outcome === undefined || outcome === "unavailable")) return "offline";
  return outcome ?? "loading";
}
