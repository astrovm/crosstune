// Two jobs. Keeps what each music tab says it plays, for the lyrics panel to read. And catches a top-level navigation to a music link, finds the same item in the service the user
// prefers, and sends the tab there. It cannot cancel the navigation (a page can't be held while
// the services are asked), so it lets it start and replaces it; when anything goes wrong it does
// nothing, and the original link opens as it would have without the extension.

import { decide } from "./destination.ts";
import { realFetcher } from "./http.ts";
import { AMAZON_MATCH, PLAYER_MATCHES, WATCHED_HOSTS } from "./hosts.ts";
import { serviceFor } from "./services.ts";
import { loadSettings } from "./settings.ts";
import { SONG_MESSAGE, STOP_AMAZON, songsIn, tabKey, type SongMessage } from "./song.ts";

/** The whole job has this long, so a slow service never leaves a link half done. */
const DEADLINE_MS = 8_000;

/** The latest navigation of each tab, so an answer that comes late for an older one is dropped. */
const latest = new Map<number, number>();
let counter = 0;

/** The link each tab was last sent away from. Going Back lands on it again, and must stay there. */
const sentFrom = new Map<number, string>();

/**
 * Each tab's last navigation, and when. Firefox tells of a navigation to another site twice, once
 * more as it moves it to that site's own process; the second is the same one, and is let be.
 */
const lastSeen = new Map<number, { url: string; at: number }>();
const SAME_NAVIGATION_MS = 1_000;

function country(): string {
  const region = navigator.language.split("-")[1] ?? "";
  return region.length === 2 ? region.toUpperCase() : "";
}

async function onNavigation(details: chrome.webNavigation.WebNavigationBaseCallbackDetails): Promise<void> {
  if (details.frameId !== 0) return;
  const { tabId, url } = details;
  const seen = lastSeen.get(tabId);
  lastSeen.set(tabId, { url, at: details.timeStamp });
  if (seen !== undefined && seen.url === url && details.timeStamp - seen.at < SAME_NAVIGATION_MS) return;
  if (sentFrom.get(tabId) === url) {
    sentFrom.delete(tabId);
    return;
  }
  const settings = await loadSettings();
  if (!settings.enabled) return;
  const mine = ++counter;
  latest.set(tabId, mine);

  const abort = new AbortController();
  const timer = setTimeout(() => abort.abort(), DEADLINE_MS);
  try {
    const decision = await decide(url, settings.service, { fetch: realFetcher(5_000, abort.signal), country: country() });
    if (decision.kind !== "go" || latest.get(tabId) !== mine) return;
    // The tab may have gone elsewhere since; only a music page is ours to replace.
    const tab = await chrome.tabs.get(tabId);
    const now = tab.pendingUrl ?? tab.url;
    if (now !== undefined && serviceFor(now) === null) return;
    sentFrom.set(tabId, url);
    await chrome.tabs.update(tabId, { url: decision.url });
  } catch {
    // The tab is gone or the browser refused; the link stays as it was.
  } finally {
    clearTimeout(timer);
    if (latest.get(tabId) === mine) latest.delete(tabId);
  }
}

chrome.webNavigation.onBeforeNavigate.addListener((details) => void onNavigation(details), {
  url: WATCHED_HOSTS.map((hostEquals) => ({ hostEquals })),
});

// Spotify's short links live on a subdomain of their own for each sender.
chrome.webNavigation.onBeforeNavigate.addListener((details) => void onNavigation(details), { url: [{ hostSuffix: ".spotify.link" }] });

// Permission checks can outlive a page, a track or the grant itself.
const checking = new Map<number, Promise<boolean>>();

function forgetTab(tabId: number): void {
  checking.delete(tabId);
  void chrome.storage.session.remove(tabKey(tabId));
}

chrome.tabs.onRemoved.addListener((tabId) => {
  latest.delete(tabId);
  sentFrom.delete(tabId);
  lastSeen.delete(tabId);
  forgetTab(tabId);
});

// Chrome can leave an existing content script running after its host access
// is removed. Stop those players and discard their sessions, even after a
// service worker restart. A late report must still pass the permission check.
chrome.permissions.onRemoved.addListener(async ({ origins }) => {
  if (!origins?.includes(AMAZON_MATCH)) return;
  checking.clear();
  // Idle players have no stored song, and after revocation the browser
  // can hide their URLs. Only our Amazon script acts on this message.
  for (const tab of await chrome.tabs.query({})) {
    if (tab.id !== undefined) void chrome.tabs.sendMessage(tab.id, { type: STOP_AMAZON }).catch(() => {});
  }
  for (const song of songsIn(await chrome.storage.session.get(null))) {
    if (song.amazon) forgetTab(song.tabId);
  }
});

// What a music tab says it plays, kept for the session, each tab under a key of its own.
chrome.runtime.onMessage.addListener((message: Partial<SongMessage> | undefined, sender) => {
  const tabId = sender.tab?.id;
  if (message?.type !== SONG_MESSAGE || sender.id !== chrome.runtime.id || tabId === undefined) return;
  if (message.song === null || message.song === undefined) return forgetTab(tabId);
  const entry = { ...message.song, tabId, at: Date.now() };
  if (sender.url === undefined) return;
  if (sender.url.startsWith("https://music.amazon.com/")) {
    const access = chrome.permissions.contains({ origins: [AMAZON_MATCH] });
    checking.set(tabId, access);
    void access.then((granted) => {
      if (checking.get(tabId) !== access) return;
      checking.delete(tabId);
      if (granted) void chrome.storage.session.set({ [tabKey(tabId)]: { ...entry, amazon: true } });
    });
  } else {
    checking.delete(tabId);
    void chrome.storage.session.set({ [tabKey(tabId)]: entry });
  }
});

// A tab that goes to a new page has stopped playing what it was; if it's a music page, it says so again.
chrome.webNavigation.onCommitted.addListener((details) => {
  if (details.frameId === 0) forgetTab(details.tabId);
});

// A static match would require Amazon access on upgrade. The browser checks the optional
// host grant before injecting a registered script, including after access is revoked.
chrome.runtime.onInstalled.addListener(async () => {
  const id = "amazon-music";
  const registered = await chrome.scripting.getRegisteredContentScripts({ ids: [id] });
  if (registered.length === 0) {
    await chrome.scripting.registerContentScripts([{ id, matches: [AMAZON_MATCH], js: ["content.js"] }]);
  }
});

/** What only Firefox has: its sidebar, the panel's place there. */
const firefoxSidebar = (globalThis as { browser?: { sidebarAction?: { toggle(): Promise<void> } } }).browser?.sidebarAction;

// The toolbar button opens the lyrics. The settings are one button further, in the panel.
if (firefoxSidebar !== undefined) {
  chrome.action.onClicked.addListener(() => void firefoxSidebar.toggle());
} else {
  void chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: true });
  // Chrome doesn't give a tab already open the content script when the extension arrives.
  chrome.runtime.onInstalled.addListener(() => {
    void chrome.tabs.query({ url: PLAYER_MATCHES }).then((tabs) => {
      for (const tab of tabs) {
        if (tab.id !== undefined) void chrome.scripting.executeScript({ target: { tabId: tab.id }, files: ["content.js"] }).catch(() => {});
      }
    });
  });
}
