// The lyrics panel: the words of what's playing. Chrome, Edge and Brave show it in their side panel,
// Firefox in its sidebar. It asks the lyrics sites only while it's open and only for the song
// playing, so nothing is looked up until someone wants to read it. The words can be shown in Latin
// letters, worked out here, and translated, which sends them to Google Translate only once someone
// turns that on, and never when they're in the language they'd go into.

import { HOST_PERMISSIONS } from "./hosts.ts";
import { realFetcher, Unreachable, type Fetcher, type Reply } from "./http.ts";
import { findLyrics, hasTiming, type Lyrics } from "./lyrics.ts";
import { activeLine, fitsLength, follows, translates, viewOf, withKnownLength, type View } from "./panelview.ts";
import { isKorean, latinLine, scriptOf, type Script } from "./readings.ts";
import { POSITION_MESSAGE, currentSong, sameRecording, songsIn, type PlayerPosition, type TabSong } from "./song.ts";
import { linesToSend, sungIn, translate, translationTarget, untoldChinese, wordsToDetect, type Detected, type Kept } from "./translation.ts";

const REQUEST_TIMEOUT_MS = 5_000;
const POSITION_MS = 300;
/** Someone scrolling is reading somewhere else: the words wait this long before following again. */
const SCROLL_PAUSE_MS = 5_000;
/** The words of songs heard lately, so going back to one doesn't ask again. */
const REMEMBERED_SONGS = 30;

function element(id: string): HTMLElement {
  const found = document.getElementById(id);
  if (found === null) throw new Error(`Missing #${id}`);
  return found;
}

function icon(id: string): SVGElement {
  const found = document.querySelector<SVGElement>(`svg#${id}`);
  if (found === null) throw new Error(`Missing #${id}`);
  return found;
}

const say = (key: string) => chrome.i18n.getMessage(key);

for (const node of document.querySelectorAll<HTMLElement>("[data-i18n]")) node.textContent = say(node.dataset["i18n"] ?? "");
for (const node of document.querySelectorAll<HTMLElement>("[data-i18n-label]")) {
  const label = say(node.dataset["i18nLabel"] ?? "");
  node.setAttribute("aria-label", label);
  node.title = label;
}
document.documentElement.lang = chrome.i18n.getUILanguage();

const nodes = {
  song: element("song"),
  title: element("title"),
  artist: element("artist"),
  words: element("words"),
  state: element("state"),
  scroller: element("scroller"),
  skeleton: element("skeleton"),
  message: element("message"),
  action: element("action"),
  latin: element("latin"),
  translate: element("translate"),
  translateFailed: element("translate-failed"),
  translateProblem: element("translate-problem"),
};

const icons: Partial<Record<View, SVGElement>> = {
  access: icon("icon-problem"),
  noSong: icon("icon-note"),
  instrumental: icon("icon-note"),
  none: icon("icon-none"),
  offline: icon("icon-offline"),
  unavailable: icon("icon-problem"),
};

const messages: Partial<Record<View, string>> = {
  access: "optionsAccess",
  noSong: "lyricsNoSong",
  instrumental: "lyricsInstrumental",
  none: "lyricsNone",
  offline: "lyricsOffline",
  unavailable: "lyricsUnavailable",
};

const actions: Partial<Record<View, string>> = { access: "optionsAllow", unavailable: "lyricsRetry" };

let access = true;
let song: TabSong | null = null;
let lyrics: Lyrics | null = null;
/** The look-up under way: a new song replaces it, and its late answer is dropped. */
type Lookup = { controller: AbortController; replies: Map<string, Promise<Reply>> };
let looking: Lookup | undefined;
let drawn = "";
let lit = -1;
let scrolledAt = 0;
// The player can report its length after lookup. Keep that duration separate
// from the lookup key and from the timing supplied by the lyrics site.
let remembered: { song: TabSong; answer: Lyrics; heardMs: number | undefined; shortestMs: number; timing: "matched" | "borrowed" | "other" }[] = [];
let view: View = "noSong";

/** What's added under each line, off until someone turns it on, as in the app; kept on this device. */
const layers = { latin: false, translate: false };
const target = translationTarget(chrome.i18n.getUILanguage());
/** Lines translated lately, so a song heard again isn't sent again. */
const kept: Kept = new Map();
/** The lines shown, and what's worked out from them. */
let texts: string[] = [];
let script: Script | null = null;
/** The language the lines are in, e.g. "en"; null when the browser isn't sure, undefined while it reads them. */
let language: string | null | undefined;
let translations: (string | null)[] | null = null;
/** Where the translation is: "offline" when it was asked for with no network, and waits for it. */
let translating: "idle" | "asking" | "failed" | "offline" = "idle";
let translatingFor: AbortController | undefined;

function stopFollowing(): void {
  delete nodes.words.dataset["playback"];
  nodes.words.classList.remove("following");
  nodes.words.children[lit]?.classList.remove("now");
  lit = -1;
}

function drawWords(): void {
  if (lyrics?.kind !== "found") return;
  // A duration arriving late need not replace the words or their translations.
  const key = JSON.stringify([lyrics.words, lyrics.lines]);
  if (drawn === key) return;
  // A clock poll can light the old line while a replacement is loading.
  // The same index in the new DOM still needs its first highlight.
  stopFollowing();
  drawn = key;
  texts = lyrics.lines.length > 0 ? lyrics.lines.map((line) => line.text) : lyrics.words.split("\n");
  script = scriptOf(texts);
  language = undefined;
  translations = null;
  translating = "idle";
  translatingFor?.abort();
  nodes.words.replaceChildren(
    ...texts.map((text) => {
      const line = document.createElement("p");
      line.textContent = text;
      if (text === "") line.className = "gap";
      else if (isKorean(text)) line.className = "korean";
      return line;
    }),
  );
  nodes.scroller.scrollTop = 0;
  drawLayers();
  void readLanguage(key);
}

/** Under each line, what's turned on: the line in Latin letters, and its translation once it's come. */
function drawLayers(): void {
  [...nodes.words.children].forEach((line, at) => {
    for (const layer of line.querySelectorAll(".layer")) layer.remove();
    const text = texts[at] ?? "";
    const latin = layers.latin && script !== null ? latinLine(text, script) : "";
    const translation = layers.translate ? (translations?.[at] ?? null) : null;
    if (latin !== "") line.append(layerOf("latin", latin));
    if (translation !== null) line.append(layerOf("translation", translation, target));
  });
}

function layerOf(kind: string, text: string, lang?: string): HTMLElement {
  const layer = document.createElement("span");
  layer.className = `layer ${kind}`;
  layer.textContent = text;
  if (lang !== undefined) layer.lang = lang;
  return layer;
}

/** The tools for what can be added: each only where it can add something, and pressed while it does. */
function drawTools(): void {
  const words = view === "words";
  nodes.latin.hidden = !words || script === null;
  nodes.latin.setAttribute("aria-pressed", String(layers.latin));
  nodes.translate.hidden = !words || !translates(language, target);
  nodes.translate.setAttribute("aria-pressed", String(layers.translate));
  nodes.translate.setAttribute("aria-busy", String(layers.translate && translating === "asking"));
  // Said once, in words, under the tools: it couldn't be had, or there's no network to ask with.
  const problem = translating === "failed" || translating === "offline";
  nodes.translateFailed.hidden = nodes.translate.hidden || !layers.translate || !problem;
  if (problem) nodes.translateProblem.textContent = say(translating === "offline" ? "lyricsOffline" : "lyricsTranslationFailed");
}

/** Which language the words are in, worked out by the browser itself, so a song in the reader's own isn't sent. */
async function readLanguage(key: string): Promise<void> {
  const detected = await tell(wordsToDetect(texts));
  const found = detected === null ? null : sungIn(detected, texts, untoldChinese(target));
  if (drawn !== key) return;
  language = found;
  drawTools();
  void translateWords();
}

/** What the browser tells of [text]'s language, on the device; null when it can't say. */
async function tell(text: string): Promise<Detected | null> {
  try {
    return await chrome.i18n.detectLanguage(text);
  } catch {
    return null;
  }
}

async function translateWords(): Promise<void> {
  if (view !== "words" || !layers.translate || !translates(language, target) || translations !== null || translating === "asking") return;
  if (!navigator.onLine) {
    // Asked again once back online.
    translating = "offline";
    drawTools();
    return;
  }
  const key = drawn;
  const mine = new AbortController();
  translatingFor = mine;
  translating = "asking";
  drawTools();
  // A line the browser is sure is in the reader's own language stays here, even in a song it can't tell.
  const sending = await linesToSend(texts, target, tell);
  if (mine.signal.aborted || drawn !== key) return;
  const rows = await translate(sending, target, realFetcher(REQUEST_TIMEOUT_MS, mine.signal), kept);
  if (mine.signal.aborted || drawn !== key) return;
  if (rows === null) translations = null;
  else {
    const byLine = new Map(sending.map((line, at) => [line, rows[at]]));
    translations = texts.map((line) => byLine.get(line) ?? null);
  }
  // The network can go while it's asked: that's said as it is, and asked again once back.
  translating = rows !== null ? "idle" : navigator.onLine ? "failed" : "offline";
  drawLayers();
  drawTools();
}

function setLayers(change: Partial<typeof layers>): void {
  Object.assign(layers, change);
  if (!layers.translate && translating === "asking") {
    translatingFor?.abort();
    translating = "idle";
  }
  drawLayers();
  drawTools();
  void translateWords();
}

function draw(): void {
  view = viewOf({ access, online: navigator.onLine, song, lyrics });
  nodes.song.hidden = song === null;
  nodes.title.textContent = song?.title ?? "";
  nodes.artist.textContent = song?.artist ?? "";
  nodes.words.hidden = view !== "words";
  nodes.words.dataset["recording"] = JSON.stringify(song);
  nodes.state.hidden = view === "words";
  nodes.state.setAttribute("aria-busy", String(view === "loading"));
  nodes.skeleton.hidden = view !== "loading";
  // An <svg> has no .hidden of its own, only the attribute.
  for (const shape of Object.values(icons)) shape.toggleAttribute("hidden", shape !== icons[view]);
  const message = view === "loading" ? "" : say(messages[view] ?? "");
  nodes.message.textContent = message;
  nodes.message.hidden = message === "";
  if (view === "loading") nodes.state.setAttribute("aria-label", say("lyricsLoading"));
  else nodes.state.removeAttribute("aria-label");
  const action = actions[view];
  nodes.action.hidden = action === undefined;
  if (action !== undefined) nodes.action.textContent = say(action);
  nodes.action.dataset["view"] = view;
  if (view === "words") drawWords();
  else if (drawn !== "") {
    // A retry on reconnect belongs only to the lyrics still on screen.
    translatingFor?.abort();
    stopFollowing();
    drawn = "";
    texts = [];
    language = undefined;
    script = null;
    translations = null;
    translating = "idle";
    nodes.words.replaceChildren();
  }
  drawTools();
}

// Keep lookup keys immutable. An exact query can have returned a different
// take, and learning the live duration cannot make that sheet an exact match.
function cached(forSong: TabSong): { known: Lyrics | undefined; provisional: Lyrics[] } {
  const length = forSong.lengthMs;
  // Reopening a preview can cache several copies. The visible one may
  // differ from the newest fallback while the full recording loads.
  const provisional: Lyrics[] = [];
  let exact: Lyrics | undefined;
  let closest: Lyrics | undefined;
  let bestGap = Infinity;
  let readable: Lyrics | undefined;
  const matches = remembered.filter((entry) => sameRecording(entry.song, forSong));
  for (const { song: recording, answer, heardMs, timing } of matches) {
    if (recording.lengthMs === length) exact ??= answer;
    if (length === undefined || answer.kind !== "found") continue;
    // A preview can return the full song's words. The sheet's duration identifies
    // that recording even if the request was made during a different take.
    // keepTiming assigns a player duration only when the lines fit. A
    // preview shorter than the final lyric cannot identify the full take.
    const timedFor = answer.lengthMs ?? (answer.lines.length === 0 ? heardMs : undefined);
    // A preview can still show the words it fetched, even after a full
    // replay established that their timing belongs to the longer take.
    if (!navigator.onLine && heardMs !== undefined && fitsLength(heardMs, length)) readable ??= answer;
    if (!fitsLength(timedFor, length)) continue;
    if (answer.lines.length === 0 || !navigator.onLine) readable ??= answer;
    if (!hasTiming(answer, length)) continue;
    // Borrowing words from a preview can limit later offline replays. It
    // cannot establish which timing the full recording would return.
    if (timedFor === undefined || timing !== "matched") {
      provisional.push(answer);
      continue;
    }
    // Prefer the closest sheet, as in lookup. Break a tie with the original query.
    const gap = Math.abs(timedFor - length);
    if (gap < bestGap || (gap === bestGap && recording.lengthMs === length)) {
      closest = answer;
      bestGap = gap;
    }
  }
  return { known: closest ?? readable ?? exact, provisional };
}

// Bind a sheet without a stated duration to the first player it fits.
// A later replay or a rounded clock must not move that reference.
function keepTiming(answer: Lyrics, player: TabSong, onlyIfMatched = false): boolean {
  const { lengthMs } = player;
  if (answer.kind !== "found" || answer.lengthMs !== undefined || lengthMs === undefined || !hasTiming(answer, lengthMs)) return false;
  // Decide once, when the timing is first bound. A later preview must not
  // invalidate a full recording that was already following the player.
  const entry = remembered.find((entry) => entry.answer === answer);
  if (entry === undefined) {
    // A fresh lookup has already ranked the copies with this duration.
    answer.lengthMs = lengthMs;
    return true;
  }
  const shortest = Math.min(lengthMs, ...remembered
    .filter((other) => sameRecording(other.song, entry.song))
    .map((other) => other.shortestMs));
  // If the original player has not reported a duration, a different tab
  // can borrow the words but cannot confirm that they match its recording.
  // If the same search would select a different recording, the original
  // words can be read offline but cannot supply that recording's timing.
  let timing: typeof entry.timing = "matched";
  if (answer.prefersOther?.(lengthMs)) timing = "other";
  else if (entry.song.tabId !== player.tabId || !fitsLength(entry.song.lengthMs ?? shortest, lengthMs)) timing = "borrowed";
  if (onlyIfMatched && timing !== "matched") return false;
  // A replay can close before its first clock. Keep the duration that
  // confirmed these words so a later player cannot claim them offline.
  entry.heardMs ??= lengthMs;
  answer.lengthMs = lengthMs;
  entry.timing = timing;
  return timing === "matched";
}

// The first duration can come from storage or a position reply. Even a
// preview too short for the timestamps can show the same words offline.
function noteDuration(player: TabSong, visible: Lyrics | null): boolean {
  const lengthMs = player.lengthMs;
  // A shorter player can disappear before its lookup returns. Remember
  // that evidence without assigning its duration to another player's sheet.
  if (lengthMs !== undefined) {
    for (const entry of remembered) {
      if (sameRecording(entry.song, player)) entry.shortestMs = Math.min(entry.shortestMs, lengthMs);
    }
  }
  return bindPlayerDuration(visible, lengthMs);
}

// Plain words have no timing of their own. When a later player reuses them,
// its first known duration still identifies the recording for offline replay.
function bindPlayerDuration(visible: Lyrics | null, lengthMs: number | undefined): boolean {
  const entry = remembered.find((entry) => entry.answer === visible);
  if (entry !== undefined) entry.heardMs ??= lengthMs;
  return fitsLength(entry?.heardMs, lengthMs);
}

function cancelLookup(): void {
  looking?.controller.abort();
  looking = undefined;
}

async function look(forSong: TabSong, visible: Lyrics | null = null): Promise<void> {
  cancelLookup();
  // A durationless replay can briefly show words from a different take.
  // When its first length rules that take out, select as on a fresh open.
  const fits = noteDuration(forSong, visible);
  if (visible?.kind !== "found" || visible.lines.length === 0) visible = null;
  // Keep the preview readable during a search for the preferred copy.
  // Its timestamps cannot follow the longer recording.
  else if (!fits && !(navigator.onLine && forSong.lengthMs !== undefined && visible.prefersOther?.(forSong.lengthMs))) visible = null;
  const { known, provisional } = cached(forSong);
  if (known !== undefined && (visible === null || hasTiming(known, forSong.lengthMs))) {
    bindPlayerDuration(known, forSong.lengthMs);
    keepTiming(known, forSong);
    lyrics = known;
    draw();
    return;
  }
  // A cached answer that wins for this duration needs no new lookup.
  // Leave borrowed words unbound while a better match is loading.
  lyrics = visible ?? provisional[0] ?? null;
  const matched = lyrics !== null && keepTiming(lyrics, forSong, visible === null);
  draw();
  if (matched || !navigator.onLine) return;
  await selectLyrics(forSong, lyrics, { controller: new AbortController(), replies: new Map() });
}

// A duration can arrive after a site has already selected a recording. Start
// selection again with a stable song, sharing only this lookup's requests.
// Different videos use the same POST URL. Retries of the same request must
// still reach the site, so match each attempt separately.
async function selectLyrics(forSong: TabSong, visible: Lyrics | null, selection: Lookup): Promise<void> {
  looking = selection;
  const fetch = realFetcher(REQUEST_TIMEOUT_MS, selection.controller.signal);
  const attempts = new Map<string, number>();
  const ask: Fetcher = async (url, init) => {
    if (looking !== selection) throw new Unreachable("The player changed");
    const request = JSON.stringify([url, init?.body]);
    const attempt = attempts.get(request) ?? 0;
    attempts.set(request, attempt + 1);
    const key = attempt + request;
    const reply = selection.replies.get(key) ?? fetch(url, init);
    selection.replies.set(key, reply);
    return reply;
  };
  const answer = await findLyrics(forSong, ask);
  if (looking !== selection) return;
  // Reselection can finish while the earlier video is still loading.
  cancelLookup();
  // A failed timing refresh must not erase words that the listener can still read.
  if (visible !== null) {
    // The next clock can correct the length even after the reply arrives.
    // A timing refresh must never replace a timed sheet with plain words.
    if (!hasTiming(answer, forSong.lengthMs)) return;
    if (hasTiming(visible, forSong.lengthMs)) {
      // A preview can still show its words offline. Its inferred duration
      // must never outrank the timing returned for the full recording.
      remembered = remembered.flatMap((entry) => {
        if (entry.answer !== visible) return [entry];
        if (fitsLength(entry.heardMs, forSong.lengthMs)) return [];
        return [{ ...entry, answer: { ...entry.answer, lines: [], lengthMs: entry.heardMs } }];
      });
    }
  }
  // A site that wouldn't answer may yet: that isn't kept.
  if (answer.kind !== "unavailable") {
    const heardMs = forSong.lengthMs;
    keepTiming(answer, forSong);
    remembered.unshift({ song: forSong, answer, heardMs, shortestMs: heardMs ?? Infinity, timing: "matched" });
    if (remembered.length > REMEMBERED_SONGS) remembered.pop();
  }
  lyrics = answer;
  // Rounding was harmless while waiting. Recheck the latest duration against
  // the returned sheet before showing it, even if the session never changes again.
  if (song !== forSong) await readSong();
  else draw();
}

function retry(): void {
  if (song === null) return;
  if (lyrics?.kind !== "found") void look(song);
  else if (lyrics.lines.length > 0 && (!hasTiming(lyrics, song.lengthMs) || cached(song).provisional.includes(lyrics))) void look(song, lyrics);
}

function recordingFor(previous: TabSong | null, selected: TabSong | null): TabSong | null {
  // Rounding usually leaves the same timing in range, but it can also make a
  // different cached copy closer. Use the same selection as a fresh replay.
  if (selected?.lengthMs !== undefined) {
    const best = cached(selected).known;
    if (best !== undefined && best !== lyrics && hasTiming(best, selected.lengthMs)) return selected;
  }
  return withKnownLength(previous, selected, lyrics);
}

async function readSong(): Promise<void> {
  const selected = currentSong(songsIn(await chrome.storage.session.get(null)));
  const previous = song;
  const next = recordingFor(previous, selected);
  const sameSong = next !== null && previous !== null && sameRecording(next, previous);
  const samePlayer = sameSong && previous.tabId === next.tabId && fitsLength(previous.lengthMs, next.lengthMs);
  // A different player always needs a new clock. For a correction on this
  // player, drawWords resets the highlight if the lines themselves change.
  if (!samePlayer || (lyrics !== null && !hasTiming(lyrics, next.lengthMs))) stopFollowing();
  song = next;
  if (next === null) {
    cancelLookup();
    lyrics = null;
    draw();
  } else if (!sameSong || next.lengthMs !== previous.lengthMs) {
    // A site can already have returned words while the others are still
    // loading. Rank the replies with the new duration without losing those
    // words if the network fails before the last site answers.
    if (samePlayer && looking !== undefined && lyrics === null && cached(next).known === undefined) {
      draw();
      void selectLyrics(next, null, { ...looking });
    } else void look(next, samePlayer ? lyrics : null);
  } else draw();
}

async function askPosition(tabId: number): Promise<PlayerPosition | null> {
  try {
    return ((await chrome.tabs.sendMessage(tabId, { type: POSITION_MESSAGE })) as PlayerPosition | null | undefined) ?? null;
  } catch {
    return null;
  }
}

async function followMusic(): Promise<void> {
  const source = song;
  if (source === null) return;
  if (document.visibilityState !== "visible" || lyrics?.kind !== "found" || lyrics.lines.length === 0) return;
  const position = await askPosition(source.tabId);
  if (song !== source || nodes.words.hidden) return;
  if (position === null || !sameRecording(source, position) || !fitsLength(source.lengthMs, position.durationMs)) {
    stopFollowing();
    return;
  }
  // Clock and metadata corrections can arrive in either order. Choose the
  // closest timing without moving the reference duration on each clock tick.
  const live = { ...source, lengthMs: position.durationMs };
  const matchesPlayer = noteDuration(live, lyrics);
  const { known } = cached(live);
  if (known?.kind === "found" && known !== lyrics && hasTiming(known, position.durationMs)) {
    lyrics = known;
    draw();
  }
  if (!follows(lyrics, position)) {
    stopFollowing();
    if (!matchesPlayer && source.lengthMs === undefined) {
      song = live;
      void look(live, lyrics);
    }
    return;
  }
  // A clock correction can put the last line back inside the recording
  // before storage catches up. A retry for the old length is then obsolete.
  if (source.lengthMs === undefined || !hasTiming(lyrics, source.lengthMs)) {
    cancelLookup();
    song = live;
    keepTiming(lyrics, live);
    // Storage will now report the same length. Retry borrowed preview
    // timing here because that update will no longer trigger a lookup.
    if (cached(live).provisional.includes(lyrics)) void look(live, lyrics);
  }
  // A replay can lose its connection while another take is loading.
  // Check its first clock before using that take to highlight or scroll.
  if (!navigator.onLine) keepTiming(lyrics, live);
  // A search without a duration may have picked a different recording.
  // Even offline, keep its words readable without claiming a timed match.
  // A preview that already had a duration can still lend its timing offline.
  const unranked = remembered.some((entry) =>
    entry.answer === lyrics && entry.timing === "other" && entry.song.lengthMs === undefined);
  if ((navigator.onLine || unranked) && cached(live).provisional.includes(lyrics)) {
    stopFollowing();
    return;
  }
  nodes.words.classList.add("following");
  // Keep the clock that actually lit this line with the display. A separate poll of the
  // same player can already be on a different tab, video or playback position.
  nodes.words.dataset["playback"] = JSON.stringify({ ...position, tabId: source.tabId });
  const now = activeLine(lyrics.lines, position.positionMs);
  if (now === lit) return;
  nodes.words.children[lit]?.classList.remove("now");
  lit = now;
  const line = nodes.words.children[now];
  line?.classList.add("now");
  if (line !== undefined && Date.now() - scrolledAt > SCROLL_PAUSE_MS) {
    const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
    line.scrollIntoView({ block: "center", behavior: calm ? "auto" : "smooth" });
  }
}

async function readAccess(): Promise<void> {
  access = await chrome.permissions.contains({ origins: HOST_PERMISSIONS });
  draw();
}

element("settings").addEventListener("click", () => void chrome.runtime.openOptionsPage());
nodes.action.addEventListener("click", () => {
  if (nodes.action.dataset["view"] === "access") void chrome.permissions.request({ origins: HOST_PERMISSIONS }).then(readAccess);
  else retry();
});
for (const kind of ["latin", "translate"] as const) {
  nodes[kind].addEventListener("click", () => {
    const change = { [kind]: !layers[kind] };
    setLayers(change);
    void chrome.storage.local.set(change);
  });
}
nodes.translateFailed.addEventListener("click", () => {
  translating = "idle";
  // The row goes once it's asked again: focus stays on the tool it belongs to.
  nodes.translate.focus();
  void translateWords();
});
for (const event of ["wheel", "touchmove", "keydown"]) nodes.scroller.addEventListener(event, () => { scrolledAt = Date.now(); }, { passive: true });
window.addEventListener("online", () => {
  retry();
  if (translating === "failed" || translating === "offline") translating = "idle";
  void translateWords();
});
window.addEventListener("offline", draw);
chrome.storage.onChanged.addListener((changes, area) => {
  if (area === "session") void readSong();
  // Turned on or off in another window's panel.
  if (area === "local" && ("latin" in changes || "translate" in changes)) {
    const now = (kind: keyof typeof layers) => (kind in changes ? changes[kind]?.newValue === true : layers[kind]);
    setLayers({ latin: now("latin"), translate: now("translate") });
  }
});
chrome.permissions.onAdded?.addListener(() => void readAccess());
chrome.permissions.onRemoved?.addListener(() => void readAccess());
setInterval(() => void followMusic(), POSITION_MS);

void chrome.storage.local
  .get({ latin: false, translate: false })
  .then((stored) => setLayers({ latin: stored["latin"] === true, translate: stored["translate"] === true }))
  .then(readAccess)
  .then(readSong);
