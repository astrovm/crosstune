// What the user chose, kept on this device only (not synced: nothing about listening leaves it).

export interface Settings {
  enabled: boolean;
  /** The service links open in, as the core knows it: "youtubemusic". */
  service: string;
}

/** YouTube Music is the app's default too. */
export const DEFAULTS: Settings = { enabled: true, service: "youtubemusic" };

export async function loadSettings(): Promise<Settings> {
  const { enabled, service } = await chrome.storage.local.get({ ...DEFAULTS });
  return { enabled: enabled !== false, service: typeof service === "string" ? service : DEFAULTS.service };
}

export async function saveSettings(change: Partial<Settings>): Promise<void> {
  await chrome.storage.local.set(change);
}
