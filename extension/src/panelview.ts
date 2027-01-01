// What the lyrics panel shows, apart from how it draws it.

import type { Outcome } from "./core.ts";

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
