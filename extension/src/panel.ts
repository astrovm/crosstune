// The lyrics panel: the words of what's playing. Chrome, Edge and Brave show it in their side panel,
// Firefox in its sidebar. It asks the lyrics sites only while it's open and only for the song
// playing, so nothing is looked up until someone wants to read it. The words can be shown in Latin
// letters and with their readings over them, worked out here, and translated, which sends them to Google
// Translate only once someone turns that on, and never when they're in the language they'd go into. The
// shared core finds the words and says which line is sung; this page tells it what plays, and draws.

import { Showing, Song, Work, beginLook, fitsLength, load, readingsOf, theCore, translatedInto, type Look, type Readings, type Ruby, type Sheet } from "./core.ts";
import { host, type Layers } from "./host.ts";
import { viewOf, type View } from "./panelview.ts";
import { currentSong, sameRecording, type PlayerPosition, type TabSong } from "./song.ts";

const POSITION_MS = 300;
/** Someone scrolling is reading somewhere else: the words wait this long before following again. */
const SCROLL_PAUSE_MS = 5_000;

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

const say = (key: string) => host.message(key);

for (const node of document.querySelectorAll<HTMLElement>("[data-i18n]")) node.textContent = say(node.dataset["i18n"] ?? "");
for (const node of document.querySelectorAll<HTMLElement>("[data-i18n-label]")) {
  const label = say(node.dataset["i18nLabel"] ?? "");
  node.setAttribute("aria-label", label);
  node.title = label;
}
document.documentElement.lang = host.language();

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
  readings: element("readings"),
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
/** How long the recording lasts, by the last that said: its player, or the tab's report. */
let lengthMs: number | undefined;
/** What's shown of the song's words, by the same rules as in the apps. There's none before the first report. */
let showing: Showing | undefined;
/** The words found, as they're shown for a recording this long. */
let sheet: Sheet | undefined;
/** The look-up under way: a new song takes its place. */
let looking: Work | undefined;
/** How long the recording was said to last when its words were last looked up. */
let askedMs: number | undefined;
let view: View = "noSong";

/** What's added to each line, off until someone turns it on, as in the app; kept on this device. */
const layers: Partial<Layers> = {};
let target = "";
/** The words on the page, and their lines, each with where it's drawn. */
let drawn: Sheet | undefined;
let lines: { text: string; row: HTMLElement }[] = [];
/** What helps read them, once it's worked out. */
let readings: Readings | undefined;
let lit: number | undefined;
let scrolledAt = 0;
/** Whether the lines may be in another language than the reader's. */
let isTranslatable = false;
/** Each line's translation, blank for one that needs none. */
let translations: string[] | undefined;
/** Where the translation is: "offline" when it was asked for with no network, and waits for it. */
let translating: "idle" | "asking" | "failed" | "offline" = "idle";
let translatingWork: Work | undefined;

function stopFollowing(): void {
  delete nodes.words.dataset["playback"];
  nodes.words.classList.remove("following");
  if (lit !== undefined) nodes.words.children[lit]?.classList.remove("now");
  lit = undefined;
}

/** Takes the lines off the page, with what was worked out from them. */
function clearWords(): void {
  stopFollowing();
  translatingWork?.end();
  translatingWork = undefined;
  drawn = undefined;
  lines = [];
  readings = undefined;
  isTranslatable = false;
  translations = undefined;
  translating = "idle";
  nodes.words.replaceChildren();
}

function drawWords(words: Sheet): void {
  // Timed better, they're still the same words, and keep their place and their translation.
  if (drawn?.hasSameWords(words)) return;
  clearWords();
  drawn = words;
  lines = words.lines().map(({ text, isKorean }) => {
    const row = document.createElement("p");
    row.textContent = text;
    if (text === "") row.className = "gap";
    else if (isKorean) row.className = "korean";
    return { text, row };
  });
  nodes.words.append(...lines.map(({ row }) => row));
  nodes.scroller.scrollTop = 0;
  void readLines(words);
  void readLanguage(words);
}

async function readLines(words: Sheet): Promise<void> {
  const read = await readingsOf(words);
  if (drawn !== words) return;
  readings = read;
  drawLayers();
  drawTools();
}

/** Draws each line with what's turned on: readings over its words, and under it the line in Latin letters, and its translation once it's come. */
function drawLayers(): void {
  lines.forEach(({ text, row }, at) => {
    const over = layers.readings ? readings?.over(at) : undefined;
    row.replaceChildren();
    // One by one: a call takes only so many at once, and a line can have more.
    for (const part of over ?? [{ text, reading: undefined }]) row.append(partOf(part));
    const latin = layers.latin ? (readings?.latin(at) ?? "") : "";
    const translation = layers.translate ? (translations?.[at] ?? "") : "";
    if (latin !== "") row.append(layerOf("latin", latin));
    if (translation !== "") row.append(layerOf("translation", translation, target));
  });
}

/** A piece of a line under its reading, which isn't the song's: it's neither read aloud nor copied. */
function partOf({ text, reading }: Pick<Ruby, "text" | "reading">): string | HTMLElement {
  if (reading === undefined) return text;
  const over = document.createElement("rt");
  over.textContent = reading;
  over.setAttribute("aria-hidden", "true");
  const part = document.createElement("ruby");
  part.append(text, over);
  return part;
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
  nodes.readings.hidden = readings?.sign === undefined;
  nodes.readings.textContent = readings?.sign ?? "";
  nodes.readings.setAttribute("aria-pressed", String(layers.readings === true));
  nodes.latin.hidden = readings?.hasLatin !== true;
  nodes.latin.setAttribute("aria-pressed", String(layers.latin === true));
  nodes.translate.hidden = !isTranslatable;
  nodes.translate.setAttribute("aria-pressed", String(layers.translate === true));
  nodes.translate.setAttribute("aria-busy", String(translating === "asking"));
  // Said once, in words, under the tools: it couldn't be had, or there's no network to ask with.
  const problem = translating === "failed" || translating === "offline";
  nodes.translateFailed.hidden = nodes.translate.hidden || !layers.translate || !problem;
  if (problem) nodes.translateProblem.textContent = say(translating === "offline" ? "lyricsOffline" : "lyricsTranslationFailed");
}

const texts = () => lines.map(({ text }) => text);

/** Whether the words can be translated, worked out by the browser itself, so a song in the reader's own language isn't sent. */
async function readLanguage(words: Sheet): Promise<void> {
  const may = await (await theCore()).isTranslatable(texts(), target);
  if (drawn !== words) return;
  isTranslatable = may;
  drawTools();
  void translateWords();
}

async function translateWords(): Promise<void> {
  if (!isTranslatable || !layers.translate || translations !== undefined || translating === "asking") return;
  if (!navigator.onLine) {
    // Asked again once back online.
    translating = "offline";
    drawTools();
    return;
  }
  const work = new Work();
  translatingWork = work;
  translating = "asking";
  drawTools();
  const answer = await (await theCore()).translate(texts(), target, work.dropped);
  if (answer === undefined || translatingWork !== work) return;
  work.end();
  if (answer.outcome === "lines") translations = answer.lines;
  // Read whole, they're in the reader's language after all.
  if (answer.outcome === "notNeeded") isTranslatable = false;
  // The network can go while it's asked: that's said as it is, and asked again once back.
  translating = answer.outcome !== "failed" ? "idle" : navigator.onLine ? "failed" : "offline";
  drawLayers();
  drawTools();
}

function setLayers(change: Partial<Layers>): void {
  Object.assign(layers, change);
  if (!layers.translate && translating === "asking") {
    translatingWork?.end();
    translatingWork = undefined;
    translating = "idle";
  }
  drawLayers();
  drawTools();
  void translateWords();
}

function draw(): void {
  view = viewOf({ access, online: navigator.onLine, hasSong: song !== null, outcome: showing?.outcome });
  const named = song === null ? undefined : Song.of(song);
  nodes.song.hidden = named === undefined;
  nodes.title.textContent = named?.title ?? "";
  nodes.artist.textContent = named?.artist ?? "";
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
  if (view === "words" && sheet !== undefined) drawWords(sheet);
  else clearWords();
  drawTools();
}

/** Takes the words as they're shown now. */
function fit(): void {
  sheet = showing?.sheet();
  if (sheet?.isTimed !== true) stopFollowing();
}

/** Shows what was found, unless what's on the page is better. */
function show(answer: Look): void {
  showing?.found(answer);
  fit();
  draw();
}

/** What plays, as long as it's known to be. */
function recordingOf(playing: TabSong): Song | undefined {
  return Song.of({ ...playing, ...(lengthMs === undefined ? {} : { lengthMs }) });
}

/** Whether a recording's words were found before. None were while the core loads. */
let isKept = (_: Song): boolean => false;

/** Looks for the words of what plays. Any already shown for it stay meanwhile. Only a look that `isAnew` asks the sites again. */
async function look(playing: TabSong, isAnew: boolean): Promise<void> {
  looking?.end();
  beginLook(isAnew);
  const work = new Work();
  looking = work;
  askedMs = lengthMs;
  showing?.look();
  draw();
  const named = recordingOf(playing);
  if (named === undefined) return;
  const core = await theCore();
  isKept = (song) => core.isKept(song);
  const first = await core.look(named, work.dropped);
  if (first === undefined || looking !== work) return;
  show(first);
  // With another copy to look for, that one is timed better instead.
  if (!first.isFinal && showing?.isOutdated !== true) {
    const better = await core.retimed(named, first, work.dropped);
    if (better === undefined || looking !== work) return;
    show(better);
  }
  work.end();
  looking = undefined;
  lookForLength();
}

/**
 * Looks again when other words may be nearer, now that it's known how long the recording is, once the look under way is done. Or at once
 * when there's nothing to wait for: the recording's words are kept, or it's another recording, for which the sites are asked again.
 */
function lookForLength(): void {
  if (song === null || (showing?.outcome !== undefined && !showing.isOutdated)) return;
  const isAnother = !fitsLength(askedMs, lengthMs);
  const named = recordingOf(song);
  if (looking === undefined || isAnother || (named !== undefined && isKept(named))) void look(song, isAnother);
}

function hear(length: number | undefined): void {
  if (showing?.lasts(length) !== true) return;
  lengthMs = length;
  fit();
  lookForLength();
}

function retry(): void {
  if (song !== null && (showing?.outcome !== "words" || showing.isFallback)) void look(song, true);
}

/** Whether two reports are of one song. An album that comes later can change which song a title names, or say no one sings in it. */
function isSameSong(one: TabSong, other: TabSong): boolean {
  const [before, after] = [Song.of(one), Song.of(other)];
  return sameRecording(one, other) && before !== undefined && after !== undefined && before.isSameSong(after);
}

async function readSong(): Promise<void> {
  // What isn't a song, such as a talk, goes no further.
  const next = currentSong((await host.songs()).filter((playing) => Song.of(playing) !== undefined));
  const previous = song;
  song = next;
  const isSame = next !== null && previous !== null && isSameSong(previous, next);
  const isSamePlayer = previous?.tabId === next?.tabId;
  // The words may be of the recording another player had, and one that doesn't say how long its own is can have any.
  const isAnyRecording = !isSamePlayer && next?.lengthMs === undefined && lengthMs !== undefined;
  if (!isSame || isAnyRecording) {
    looking?.end();
    looking = undefined;
    lengthMs = next?.lengthMs;
    showing = new Showing(lengthMs);
    fit();
    if (next === null) draw();
    else void look(next, !isSame);
    return;
  }
  if (!isSamePlayer) stopFollowing();
  // A player that's closing no longer says how long the song is.
  hear(next.lengthMs);
  draw();
}

async function askPosition(tabId: number): Promise<PlayerPosition | null> {
  try {
    return (await host.position(tabId)) ?? null;
  } catch {
    return null;
  }
}

async function followMusic(): Promise<void> {
  const source = song;
  if (source === null || document.visibilityState !== "visible" || nodes.words.hidden || showing?.hasTimes !== true) return;
  const position = await askPosition(source.tabId);
  if (song !== source || nodes.words.hidden) return;
  // The player can be on another song before its tab reports it. How long the tab says it is stays, however the player's own moves.
  if (position === null || !sameRecording(source, position) || !fitsLength(source.lengthMs, position.durationMs)) {
    stopFollowing();
    return;
  }
  hear(position.durationMs);
  if (sheet === undefined || !sheet.isTimed) return;
  nodes.words.classList.add("following");
  // Keep the clock that actually lit this line with the display. A separate poll of the
  // same player can already be on a different tab, video or playback position.
  nodes.words.dataset["playback"] = JSON.stringify({ ...position, tabId: source.tabId });
  const now = sheet.lit(position.positionMs);
  if (now === lit) return;
  if (lit !== undefined) nodes.words.children[lit]?.classList.remove("now");
  lit = now;
  const line = now === undefined ? undefined : nodes.words.children[now];
  line?.classList.add("now");
  if (line !== undefined && Date.now() - scrolledAt > SCROLL_PAUSE_MS) {
    const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
    line.scrollIntoView({ block: "center", behavior: calm ? "auto" : "smooth" });
  }
}

async function readAccess(): Promise<void> {
  access = await host.access();
  draw();
}

element("settings").addEventListener("click", () => host.openSettings());
nodes.action.addEventListener("click", () => {
  if (nodes.action.dataset["view"] === "access") void host.requestAccess().then(readAccess);
  else retry();
});
for (const kind of ["readings", "latin", "translate"] as const) {
  nodes[kind].addEventListener("click", () => {
    const change = { [kind]: !layers[kind] };
    setLayers(change);
    host.saveLayers(change);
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

async function main(): Promise<void> {
  // Another window can change one while this one starts, which is newer than what was kept.
  host.onLayers(setLayers);
  await Promise.all([host.layers().then((kept) => setLayers({ ...kept, ...layers })), load()]);
  target = translatedInto(host.language());
  host.onSongs(() => void readSong());
  host.onAccess(() => void readAccess());
  setInterval(() => void followMusic(), POSITION_MS);
  await readAccess();
  await readSong();
}

void main();
