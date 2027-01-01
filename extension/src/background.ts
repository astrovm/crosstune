// Two jobs. Keeps what each music tab says it plays, for the lyrics panel to read. And catches a
// top-level navigation to a music link, finds the same item in the service the user prefers, and
// sends the tab there. It cannot cancel the navigation (a page can't be held while the services are
// asked), so it lets it start and replaces it; when anything goes wrong it does nothing, and the
// original link opens as it would have without the extension.

import { keepTab } from "./browser.ts";
import { linkOf, offered, theCore } from "./core.ts";
import { AMAZON_MATCH, PLAYER_MATCHES, WATCHED_HOSTS, isWatched } from "./hosts.ts";
import { loadSettings } from "./settings.ts";
import { SONG_MESSAGE, STOP_AMAZON, songsIn, tabKey, type SongMessage } from "./song.ts";

/** The whole job has this long, so a slow service never leaves a link half done. */
const DEADLINE_MS = 8_000;

/** The latest navigation of each tab, so an answer that comes late for an older one is dropped. */
const latest = new Map<number, number>();
let counter = 0;

/**
 * Where the addresses each tab was sent away from are kept, the latest first. Going Back lands on one again, and must stay there,
 * also once the browser has stopped this page and started it again.
 */
const sentKey = (tabId: number): string => `sent:${tabId}`;
/** Two for a page at most. */
const MAX_SENT = 2 * 20;

/**
 * A tab's navigation, and when it began. A short link only says what it's to by the page it came to, and that page can write its
 * address another way since. Whoever has to know that it came there is told, and what its later addresses named is kept.
 */
type Seen = { url: string; at: number; page?: string; now?: string; named: Item[]; comes?: () => void };

/**
 * Each tab's last navigation. Firefox tells of a navigation to another site twice, once more as it moves it to that site's own
 * process; the second is the same one, and is let be.
 */
const lastSeen = new Map<number, Seen>();
const SAME_NAVIGATION_MS = 1_000;

async function comesToItsPage(seen: Seen): Promise<void> {
  if (seen.page === undefined) await new Promise<void>((resolve) => { seen.comes = resolve; });
}

async function sentFrom(key: string): Promise<string[]> {
  const kept: { [key: string]: string[] | undefined } = await chrome.storage.session.get(key);
  return kept[key] ?? [];
}

async function onNavigation(details: chrome.webNavigation.WebNavigationBaseCallbackDetails): Promise<void> {
  if (details.frameId !== 0) return;
  const { tabId, url } = details;
  const last = lastSeen.get(tabId);
  if (last !== undefined && last.url === url && details.timeStamp - last.at < SAME_NAVIGATION_MS) return;
  const seen: Seen = { url, at: details.timeStamp, named: [] };
  lastSeen.set(tabId, seen);
  // Wherever a tab goes next, nothing still looked for its last link is for it.
  const mine = ++counter;
  latest.set(tabId, mine);
  const isStill = () => latest.get(tabId) === mine;

  try {
    const key = sentKey(tabId);
    const sent = await sentFrom(key);
    const settings = await loadSettings();
    if (!settings.enabled) return;
    const core = await theCore();
    const destination = await core.redirect(url, offered(settings.service), DEADLINE_MS);
    if (destination === undefined) return;
    // Only the page it comes to tells a link opened anew from one gone Back to, and a tab that went Back is let be.
    if (sent.includes(url)) await comesToItsPage(seen);
    if (!isStill()) return;
    // Firefox names a page gone Back to by the address it came to, and Chrome by the one it has since. One that names no music, as
    // where a site asks who it is or for consent, isn't kept: nothing is looked for there. A short link can have a page of its own.
    const page = seen.page ?? url;
    const left = [page, seen.now ?? page].filter((address) => address === url || linkOf(address) !== undefined);
    await keepTab({ [key]: [...new Set([...left, ...sent])].slice(0, MAX_SENT) }, isStill);
    if (isStill()) await chrome.tabs.update(tabId, { url: destination.url });
  } catch {
    // The tab is gone or the browser refused; the link stays as it was.
  } finally {
    if (isStill()) latest.delete(tabId);
  }
}

chrome.webNavigation.onBeforeNavigate.addListener((details) => void onNavigation(details), {
  url: WATCHED_HOSTS.map((hostEquals) => ({ hostEquals })),
});

// Spotify's short links live on a subdomain of their own for each sender.
chrome.webNavigation.onBeforeNavigate.addListener((details) => void onNavigation(details), { url: [{ hostSuffix: ".spotify.link" }] });

/** Lets a tab that went elsewhere be: what's looked for its last link isn't for it, and the same link opened again is looked for anew. */
function letGo(tabId: number): void {
  latest.delete(tabId);
  lastSeen.delete(tabId);
}

// Only a music page is ours to replace. Asked later, the browser wouldn't say where a tab went: it hides the address of a page the
// extension has no access to.
chrome.webNavigation.onBeforeNavigate.addListener(({ frameId, tabId, url }) => {
  if (frameId === 0 && !isWatched(url)) letGo(tabId);
});

type Item = NonNullable<ReturnType<typeof linkOf>>;

/** Whether both can be one item. YouTube Music has two addresses for an album, and neither says which album the other is. */
function isSame(one: Item, other: Item): boolean {
  if (one.type === other.type) return one.id === other.id;
  return [one, other].some(({ type }) => type === "album") && [one, other].some(({ id }) => id.startsWith("OLAK5uy_"));
}

/**
 * Lets a tab be when its site goes to another item without loading a page. A page that's no item says nothing: a site can ask who
 * it is before it opens the link, or write the same link its own way.
 */
async function onMoved(tabId: number, url: string): Promise<void> {
  const [seen, mine] = [lastSeen.get(tabId), latest.get(tabId)];
  if (seen === undefined || mine === undefined) return;
  seen.now = url;
  try {
    await theCore();
    const page = linkOf(url);
    if (page === undefined || latest.get(tabId) !== mine) return;
    const link = linkOf(seen.page ?? seen.url) ?? linkOf(seen.url);
    if (link === undefined) seen.page = url;
    else if ([link, ...seen.named].every((named) => isSame(named, page))) seen.named.push(page);
    else letGo(tabId);
  } catch {
    // Without the core, no tab is sent anywhere.
  }
}

chrome.webNavigation.onHistoryStateUpdated.addListener(({ frameId, tabId, url }) => {
  if (frameId === 0) void onMoved(tabId, url);
});

/**
 * What each tab said last, until it's kept. Checking for access and making room can outlive a page, a track or the grant itself,
 * and then it isn't kept.
 */
const keeping = new Map<number, { isAmazon: boolean }>();

function forgetTab(tabId: number): void {
  keeping.delete(tabId);
  void chrome.storage.session.remove(tabKey(tabId));
}

chrome.tabs.onRemoved.addListener((tabId) => {
  letGo(tabId);
  forgetTab(tabId);
  void chrome.storage.session.remove(sentKey(tabId));
});

// Chrome can leave an existing content script running after its host access
// is removed. Stop those players and discard their sessions, even after a
// service worker restart. A late report must still pass the permission check.
chrome.permissions.onRemoved.addListener(async ({ origins }) => {
  if (!origins?.includes(AMAZON_MATCH)) return;
  for (const [tabId, { isAmazon }] of keeping) if (isAmazon) keeping.delete(tabId);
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
  if (sender.url === undefined) return;
  void keepSong(tabId, message.song, sender.url.startsWith("https://music.amazon.com/"));
});

async function keepSong(tabId: number, song: object, isAmazon: boolean): Promise<void> {
  const said = { isAmazon };
  const isStill = () => keeping.get(tabId) === said;
  const entry = { ...song, tabId, at: Date.now(), ...(isAmazon ? { amazon: true } : {}) };
  keeping.set(tabId, said);
  try {
    const isAllowed = !isAmazon || (await chrome.permissions.contains({ origins: [AMAZON_MATCH] }));
    if (isAllowed && isStill()) await keepTab({ [tabKey(tabId)]: entry }, isStill);
  } finally {
    if (isStill()) keeping.delete(tabId);
  }
}

// A tab that goes to a new page has stopped playing what it was; if it's a music page, it says so again.
chrome.webNavigation.onCommitted.addListener(({ frameId, tabId, url, transitionQualifiers }) => {
  if (frameId !== 0) return;
  forgetTab(tabId);
  // Whoever goes Back to a link wants that page, and one the browser kept in memory may only be told of once it's back.
  if (transitionQualifiers.includes("forward_back")) return letGo(tabId);
  const seen = lastSeen.get(tabId);
  if (seen === undefined) return;
  seen.page = url;
  seen.comes?.();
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
