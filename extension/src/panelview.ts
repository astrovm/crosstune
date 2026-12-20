// What the lyrics panel shows, apart from how it draws it: which one state, and which line is lit.

import { fitsLength, hasTiming, type Line, type Lyrics } from "./lyrics.ts";
import { sameRecording, type Position, type TabSong } from "./song.ts";
import { untranslatedTag } from "./translation.ts";

export { fitsLength } from "./lyrics.ts";

/** Keep a known duration through rounding or unloading, only while this tab has the same recording. */
export function withKnownLength(previous: TabSong | null, next: TabSong | null, sheet: Lyrics | null = null): TabSong | null {
  if (previous === null || previous.lengthMs === undefined || next === null) return next;
  if (previous.tabId !== next.tabId || !sameRecording(previous, next) ||
    !fitsLength(previous.lengthMs, next.lengthMs)) return next;
  // Rounding can move the last sung line into or out of the recording.
  // Keep the duration used for a retry consistent with the one that can play it.
  if (next.lengthMs !== undefined && sheet?.kind === "found" && sheet.lines.length > 0 &&
    (!hasTiming(sheet, next.lengthMs) || !hasTiming(sheet, previous.lengthMs))) return next;
  return { ...next, lengthMs: previous.lengthMs };
}

export type View = "access" | "noSong" | "offline" | "loading" | "words" | "none" | "instrumental" | "unavailable";

export interface ViewInput {
  /** Whether the browser lets the extension read the music sites: Firefox asks after installing. */
  access: boolean;
  online: boolean;
  song: TabSong | null;
  /** What was found for [song], or null while looking. */
  lyrics: Lyrics | null;
}

export function viewOf({ access, online, song, lyrics }: ViewInput): View {
  if (!access) return "access";
  if (song === null) return "noSong";
  if (lyrics?.kind === "found") return "words";
  if (!online && (lyrics === null || lyrics.kind === "unavailable")) return "offline";
  if (lyrics === null) return "loading";
  if (lyrics.kind === "none") return "none";
  return lyrics.kind;
}

/** A line lights a moment before it's sung, so it's read by then. */
const LEAD_MS = 300;

/** Which of [lines], in order, is being sung at [positionMs]; -1 before the first. */
export function activeLine(lines: readonly Line[], positionMs: number): number {
  const at = positionMs + LEAD_MS;
  let found = -1;
  for (let low = 0, high = lines.length - 1; low <= high; ) {
    const middle = (low + high) >> 1;
    if ((lines[middle]?.timeMs ?? 0) <= at) {
      found = middle;
      low = middle + 1;
    } else high = middle - 1;
  }
  return found;
}

/** Whether lines can follow the music: the site says where it is, and they're timed for this recording. */
export function follows(lyrics: Lyrics | null, position: Position | null): boolean {
  return position !== null && lyrics !== null && hasTiming(lyrics, position.durationMs);
}

/**
 * Whether words sung in [language] can be translated into [target]: not while the browser is still
 * reading which language they're in, undefined, nor when they're in [target] already. Not sure, null, they can.
 */
export function translates(language: string | null | undefined, target: string): boolean {
  return language !== undefined && language !== untranslatedTag(target);
}
