// What the lyrics panel needs from the place it runs in. This is the browser extension's. The desktop and iOS
// apps show the same panel with their own, apps/src/host.ts, which their build puts in this one's place.

import { HOST_PERMISSIONS } from "./hosts.ts";
import { realFetcher, type Fetcher } from "./http.ts";
import { POSITION_MESSAGE, songsIn, type PlayerPosition, type TabSong } from "./song.ts";
import type { Detected } from "./translation.ts";

/** What can be added under each line: the line in Latin letters, and its translation. */
export interface Layers {
  latin: boolean;
  translate: boolean;
}

export interface PanelHost {
  /** The words for [key] in the reader's language. */
  message(key: string): string;
  /** The reader's language, e.g. "es-AR". */
  language(): string;
  /** What language [text] is in, told on the device. */
  detectLanguage(text: string): Promise<Detected>;
  fetcher(timeoutMs: number, signal: AbortSignal): Fetcher;
  /** Whether what's playing can be read. */
  access(): Promise<boolean>;
  requestAccess(): Promise<unknown>;
  openSettings(): void;
  /** What each player says it plays. */
  songs(): Promise<TabSong[]>;
  /** Where the player [id] is; null or undefined when it doesn't say. */
  position(id: number): Promise<PlayerPosition | null | undefined>;
  layers(): Promise<Layers>;
  saveLayers(change: Partial<Layers>): void;
  /** Says when a player says something new, and when a layer is turned on or off somewhere else, such as another window's panel. */
  onChange(songs: () => void, layers: (change: Partial<Layers>) => void): void;
  onAccess(changed: () => void): void;
}

export const host: PanelHost = {
  message: (key) => chrome.i18n.getMessage(key),
  language: () => chrome.i18n.getUILanguage(),
  detectLanguage: (text) => chrome.i18n.detectLanguage(text),
  fetcher: realFetcher,
  access: () => chrome.permissions.contains({ origins: HOST_PERMISSIONS }),
  requestAccess: () => chrome.permissions.request({ origins: HOST_PERMISSIONS }),
  openSettings: () => void chrome.runtime.openOptionsPage(),
  songs: async () => songsIn(await chrome.storage.session.get(null)),
  position: (id) => chrome.tabs.sendMessage(id, { type: POSITION_MESSAGE }),
  layers: async () => {
    const stored = await chrome.storage.local.get({ latin: false, translate: false });
    return { latin: stored["latin"] === true, translate: stored["translate"] === true };
  },
  saveLayers: (change) => void chrome.storage.local.set(change),
  onChange: (songs, layers) => chrome.storage.onChanged.addListener((changes, area) => {
    if (area === "session") songs();
    if (area !== "local") return;
    const change: Partial<Layers> = {};
    for (const kind of ["latin", "translate"] as const) if (kind in changes) change[kind] = changes[kind]?.newValue === true;
    if (Object.keys(change).length > 0) layers(change);
  }),
  onAccess: (changed) => {
    chrome.permissions.onAdded?.addListener(changed);
    chrome.permissions.onRemoved?.addListener(changed);
  },
};
