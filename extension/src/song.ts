// What's playing: what a music site tells the browser (its Media Session, the same thing Android's
// lockscreen shows), as its tab tells the extension. The core names the song from it.

import type { Playing } from "../core/pkg/core.js";

/** What a tab says it plays, in the site's own words. */
export interface TabSong extends Playing {
  tabId: number;
  /** A revoked optional player must also disappear from the current session. */
  amazon?: boolean;
  /** When the tab last said anything changed. */
  at: number;
  playing: boolean;
}

/** What tells a recording from another, as a site names it. */
type Recording = Pick<Playing, "title" | "artist" | "videoId">;

/** Where a tab's player is, for the lines to follow. It may have changed before the next settled song report. */
export interface PlayerPosition extends Recording {
  positionMs: number;
  durationMs: number;
  playing: boolean;
}

export function sameRecording(a: Recording, b: Recording): boolean {
  return a.title === b.title && a.artist === b.artist && a.videoId === b.videoId;
}

/** The song to show: the one playing, the latest to start when more than one is; else the last one heard. */
export function currentSong(songs: readonly TabSong[]): TabSong | null {
  const newest = (from: readonly TabSong[]) => from.reduce<TabSong | null>((best, song) => (best === null || song.at > best.at ? song : best), null);
  return newest(songs.filter((song) => song.playing)) ?? newest(songs);
}

const TAB_KEY = "tab:";

/** The video a YouTube address is showing, which is what its words are looked up by. */
export function videoIdOf(host: string, search: string): string | undefined {
  if (!host.endsWith(".youtube.com")) return undefined;
  return new URLSearchParams(search).get("v") ?? undefined;
}

/** Where in the browser's session storage a tab's song is kept: one key each, so tabs can't overwrite one another. */
export function tabKey(tabId: number): string {
  return `${TAB_KEY}${tabId}`;
}

export function isTabKey(key: string): boolean {
  return key.startsWith(TAB_KEY);
}

/** The songs among everything kept in the session. */
export function songsIn(kept: Record<string, unknown>): TabSong[] {
  return Object.entries(kept).flatMap(([key, value]) => (isTabKey(key) ? [value as TabSong] : []));
}

export const SONG_MESSAGE = "crosstune-song";
export const STOP_AMAZON = "crosstune-stop-amazon";
export const POSITION_MESSAGE = "crosstune-position";

/** What the content script tells the background page: what plays, or null when its tab says nothing. */
export interface SongMessage {
  type: typeof SONG_MESSAGE;
  song: (Playing & { playing: boolean }) | null;
}
