// What the lyrics panel needs from the browser around it.

import { HOST_PERMISSIONS } from "./hosts.ts";
import { POSITION_MESSAGE, isTabKey, songsIn, tabKey, type PlayerPosition, type TabSong } from "./song.ts";

/** What can be added to each line: readings over its words, and under it the line in Latin letters and its translation. */
export interface Layers {
  readings: boolean;
  latin: boolean;
  translate: boolean;
}

export const host = {
  /** The words for [key] in the reader's language. */
  message: (key: string) => chrome.i18n.getMessage(key),
  /** The reader's language, e.g. "es-AR". */
  language: () => chrome.i18n.getUILanguage(),
  /** Whether what's playing can be read. */
  access: () => chrome.permissions.contains({ origins: HOST_PERMISSIONS }),
  requestAccess: () => chrome.permissions.request({ origins: HOST_PERMISSIONS }),
  openSettings: () => void chrome.runtime.openOptionsPage(),
  /** What each player says it plays. Only their own keys are read, as the words kept beside them are many times longer. */
  songs: async (): Promise<TabSong[]> => {
    const tabs = await chrome.tabs.query({});
    return songsIn(await chrome.storage.session.get(tabs.flatMap(({ id }) => (id === undefined ? [] : [tabKey(id)]))));
  },
  /** Where the player [id] is; null or undefined when it doesn't say. */
  position: (id: number): Promise<PlayerPosition | null | undefined> => chrome.tabs.sendMessage(id, { type: POSITION_MESSAGE }),
  layers: async (): Promise<Layers> => {
    const stored = await chrome.storage.local.get({ readings: false, latin: false, translate: false });
    return { readings: stored["readings"] === true, latin: stored["latin"] === true, translate: stored["translate"] === true };
  },
  saveLayers: (change: Partial<Layers>) => void chrome.storage.local.set(change),
  /** Says when a player says something new. */
  onSongs: (changed: () => void) => chrome.storage.onChanged.addListener((changes, area) => {
    if (area === "session" && Object.keys(changes).some(isTabKey)) changed();
  }),
  /** Says when a layer is turned on or off somewhere else, such as another window's panel. */
  onLayers: (changed: (change: Partial<Layers>) => void) => chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== "local") return;
    const change: Partial<Layers> = {};
    for (const kind of ["readings", "latin", "translate"] as const) {
      const one = changes[kind];
      if (one !== undefined) change[kind] = one.newValue === true;
    }
    if (Object.keys(change).length > 0) changed(change);
  }),
  onAccess: (changed: () => void) => {
    chrome.permissions.onAdded?.addListener(changed);
    chrome.permissions.onRemoved?.addListener(changed);
  },
};
