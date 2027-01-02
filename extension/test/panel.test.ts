import assert from "node:assert/strict";
import { test, type TestContext } from "node:test";
import { Japanese } from "../core/pkg/core.js";
import type { Playing } from "../src/core.ts";
import { tabKey, type PlayerPosition, type TabSong } from "../src/song.ts";
import { GOOGLE, LRCLIB, chosenOf, settled, sheetOf, urlOf, web, type Web } from "./support.ts";

/** As much of an element as the panel uses. */
class Node extends EventTarget {
  nodes: (Node | string)[] = [];
  hidden = false;
  classes = new Set<string>();
  dataset: Record<string, string> = {};
  attributes: Record<string, string> = {};
  lang = "";
  title = "";
  scrollTop = 0;
  scrolls = 0;
  focused = false;
  readonly tag: string;
  constructor(tag = "") {
    super();
    this.tag = tag;
  }
  classList = { add: (name: string) => void this.classes.add(name), remove: (name: string) => void this.classes.delete(name) };
  get children(): Node[] { return this.nodes.filter((node) => typeof node !== "string"); }
  get textContent(): string { return this.nodes.map((node) => (typeof node === "string" ? node : node.textContent)).join(""); }
  set textContent(text: string) { this.nodes = [text]; }
  get className() { return [...this.classes].join(" "); }
  set className(names: string) {
    this.classes.clear();
    for (const name of names.split(" ")) this.classes.add(name);
  }
  setAttribute(name: string, value: string) { this.attributes[name] = value; }
  removeAttribute(name: string) { delete this.attributes[name]; }
  toggleAttribute(name: string, on: boolean) { if (on) this.attributes[name] = ""; else delete this.attributes[name]; }
  append(...nodes: (Node | string)[]) { this.nodes.push(...nodes); }
  replaceChildren(...nodes: (Node | string)[]) { this.nodes = nodes; }
  scrollIntoView() { this.scrolls++; }
  focus() { this.focused = true; }
  click() { this.dispatchEvent(new Event("click")); }
}

interface Options {
  access?: boolean;
  layers?: object;
  /** What another window changes of them while this one asks for what's kept. */
  meanwhile?: object;
  language?: string;
  /** The language the browser tells of the words, each time it's asked. */
  sung?: string | (() => Promise<string | undefined>);
  /** Settles once the browser gives what the core kept, which starts the core. Only the first panel of all waits for it. */
  kept?: Promise<void>;
}

/** A line as the song has it, with neither its readings nor what's under it. */
const said = (line: Node): string =>
  line.nodes.map((node) => (typeof node === "string" ? node : node.classes.has("layer") ? "" : node.nodes[0])).join("");

/** The core outlives a panel here, so each test plays a song of its own. */
let opened = 0;

/** The panel, open in a browser of its own. */
async function open(t: TestContext, web: Web, { access = true, layers = {}, meanwhile = {}, language = "en-US", sung, kept }: Options = {}) {
  const nodes = new Map<string, Node>();
  const node = (id: string): Node => {
    const known = nodes.get(id) ?? new Node();
    nodes.set(id, known);
    return known;
  };
  const session: Record<string, TabSong> = {};
  /** What each tab says of where its player is; one that isn't here is closed. */
  const clocks: Record<number, PlayerPosition | null | Promise<PlayerPosition>> = {};
  const browser = { access, saved: [] as object[], onLine: true };
  const told: ((changes: object, area: string) => void)[] = [];
  const changed = (changes: object, area: string) => told.forEach((one) => one(changes, area));
  let accessChanged = () => {};
  /** Whether each tool was hidden when it first asked for its leave, before anything else shows. */
  let first: boolean[] | undefined;
  const window = new EventTarget();
  const page = {
    visibilityState: "visible",
    documentElement: new Node(),
    getElementById: node,
    querySelector: (selector: string) => node(selector.slice("svg#".length)),
    querySelectorAll: () => [],
    createElement: (tag: string) => new Node(tag),
  };
  Object.defineProperty(globalThis, "navigator", { value: { language, get onLine() { return browser.onLine; } }, configurable: true });
  Object.assign(globalThis, {
    window,
    matchMedia: () => ({ matches: true }),
    document: page,
    chrome: {
      runtime: { getURL: urlOf, getManifest: () => ({ version: "0.0.0" }), openOptionsPage: () => void browser.saved.push({ options: true }) },
      permissions: {
        contains: async () => {
          first ??= ["readings", "latin", "translate"].map((tool) => node(tool).hidden);
          return browser.access;
        },
        request: async () => (browser.access = true),
        onAdded: { addListener: (told: () => void) => { accessChanged = told; } },
        onRemoved: { addListener: () => {} },
      },
      tabs: {
        query: async () => [{}, ...Object.values(session).map(({ tabId }) => ({ id: tabId }))],
        sendMessage: async (id: number) => {
          if (!(id in clocks)) throw new Error("Tab closed");
          return clocks[id];
        },
      },
      storage: {
        local: { get: async (defaults: object) => (changed(meanwhile, "local"), chosenOf(defaults, layers)), set: async (change: object) => void browser.saved.push(change) },
        session: {
          get: async (keys: string[] | null) => {
            if (keys === null) await kept;
            return Object.fromEntries((keys ?? []).flatMap((key) => (key in session ? [[key, session[key]]] : [])));
          },
          set: async () => {},
        },
        onChanged: { addListener: (one: typeof changed) => void told.push(one) },
      },
      i18n: {
        getMessage: (key: string) => key,
        getUILanguage: () => language,
        detectLanguage: async () => {
          const language = typeof sung === "function" ? await sung() : sung;
          return { isReliable: language !== undefined, languages: language === undefined ? [] : [{ language, percentage: 100 }] };
        },
      },
    },
  });
  t.mock.timers.enable({ apis: ["setInterval"] });
  await import(`../src/panel.ts?${++opened}`);
  const words = node("words");
  const panel = {
    node, words, clocks, browser,
    /** The song it plays unless told otherwise. */
    title: `Song ${opened}`,
    lines: () => words.children.map(said),
    /** The line lit. */
    lit: () => words.children.filter(({ classes }) => classes.has("now")).map(said)[0],
    /** What it says instead of words. */
    message: () => (node("message").hidden ? "" : node("message").textContent),
    layersUnder: () => words.children.map(({ children }) => children.filter(({ classes }) => classes.has("layer")).map(({ textContent }) => textContent)),
    /** What's over each line's words, each after a colon. */
    over: () => words.children.map(({ nodes }) => nodes.map((node) => (typeof node === "string" ? node : node.nodes.map((part) => (typeof part === "string" ? part : part.textContent)).join(":"))).join("|")),
    /** Has a tab say what it plays. */
    play(playing: Partial<Playing>, change: Partial<TabSong> = {}) {
      const tabId = change.tabId ?? 1;
      session[tabKey(tabId)] = { host: "open.spotify.com", title: `Song ${opened}`, artist: "Band", album: "Album", tabId, at: 1, playing: true, ...playing, ...change };
      changed({ [tabKey(tabId)]: {} }, "session");
    },
    close(tabId: number) {
      delete session[tabKey(tabId)];
      delete clocks[tabId];
      changed({ [tabKey(tabId)]: {} }, "session");
    },
    turn: (change: object) => changed(change, "local"),
    /** Has a player say where it is, and the panel ask it. */
    at(positionMs: number, durationMs: number, change: Partial<PlayerPosition> = {}, tabId = 1) {
      clocks[tabId] = { title: `Song ${opened}`, artist: "Band", positionMs, durationMs, playing: true, ...change };
      t.mock.timers.tick(300);
    },
    network(on: boolean) {
      web.offline = !on;
      browser.onLine = on;
      window.dispatchEvent(new Event(on ? "online" : "offline"));
    },
    /** Has the browser's own settings give leave to read the music sites, or take it back. */
    allow(on: boolean) {
      browser.access = on;
      accessChanged();
    },
    /** Puts another tab before the page, or the page back. */
    hide(on: boolean) {
      page.visibilityState = on ? "hidden" : "visible";
    },
    /** Waits until it shows something. */
    shows: (check: () => void) => t.waitFor(check, { interval: 5, timeout: 5_000 }),
  };
  await panel.shows(() => assert.notEqual(panel.message(), ""));
  assert.deepEqual(first, [true, true, true], "there's no tool before there are words");
  return panel;
}

/** What LRCLIB has of the song the panel opened last plays. */
const onLrclib = (...sheets: Parameters<typeof sheetOf>[0][]) => () => sheets.map((sheet) => ({ ...sheetOf(sheet), trackName: `Song ${opened}` }));

const WORDS = "[00:10.00]One\n[00:15.00]Two\n[00:20.00]Three";
const LINES = ["One", "Two", "Three"];

/** How many times LRCLIB was asked. */
const looks = ({ asked }: Web) => asked.filter(({ url }) => url.startsWith(LRCLIB)).length;

// First of all, as the core starts once.
test("a length told before the core has started is looked for too", async (t) => {
  const starts = Promise.withResolvers<void>();
  // Without its length the first copy would do.
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 300, syncedLyrics: "[00:10.00]Another" }, { duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known, { kept: starts.promise });
  panel.play({});
  await panel.shows(() => assert.equal(panel.node("title").textContent, `Song ${opened}`));
  panel.play({ lengthMs: 200_000 });
  await settled();
  assert.equal(looks(known), 0);
  starts.resolve();
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
});

test("the words of what plays follow its own player", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  const named = () => [panel.node("song").hidden, panel.node("title").textContent, panel.node("artist").textContent];
  assert.equal(panel.message(), "lyricsNoSong");
  assert.deepEqual(named(), [true, "", ""]);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  assert.deepEqual([...named(), panel.message()], [false, `Song ${opened}`, "Band", ""]);
  assert.equal(panel.lit(), undefined);
  panel.at(16_000, 200_000);
  await panel.shows(() => assert.equal(panel.lit(), "Two"));
  assert.ok(panel.words.classes.has("following"));
  assert.equal(JSON.parse(panel.words.dataset["playback"] ?? "").tabId, 1);
  panel.at(16_300, 200_000);
  panel.at(21_000, 200_000);
  await panel.shows(() => assert.equal(panel.lit(), "Three"));
  assert.deepEqual(panel.words.children.map(({ scrolls }) => scrolls), [0, 1, 1]);
  // Someone who scrolled is reading elsewhere: the line is lit where it is.
  panel.node("scroller").dispatchEvent(new Event("wheel"));
  panel.at(11_000, 200_000);
  await panel.shows(() => assert.equal(panel.lit(), "One"));
  assert.equal(panel.words.children[0]?.scrolls, 0);
  // Back before the first line, none is lit.
  panel.at(2_000, 200_000);
  await panel.shows(() => assert.equal(panel.lit(), undefined));
  assert.ok(panel.words.classes.has("following"));
  // A tab that no longer says how long the song is takes nothing away.
  panel.play({});
  panel.at(16_000, 200_000);
  await panel.shows(() => assert.equal(panel.lit(), "Two"));
  panel.close(1);
  await panel.shows(() => assert.equal(panel.message(), "lyricsNoSong"));
  assert.deepEqual([panel.lines(), named()], [[], [true, "", ""]]);
  t.mock.timers.tick(300);
  assert.equal(panel.lit(), undefined);
});

test("no line stays lit by a clock that isn't the song's", async (t) => {
  const panel = await open(t, web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) }));
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const stops = async (stop: () => void) => {
    panel.at(16_000, 200_000);
    await panel.shows(() => assert.equal(panel.lit(), "Two"));
    stop();
    await panel.shows(() => assert.equal(panel.lit(), undefined));
    assert.equal(panel.words.classes.has("following"), false);
    assert.equal(panel.words.dataset["playback"], undefined);
    assert.deepEqual(panel.lines(), LINES);
  };
  // The next song, before its tab reports it; one of another length; a player that says nothing; a tab that's closing.
  await stops(() => panel.at(16_000, 200_000, { title: "Next" }));
  await stops(() => panel.at(16_000, 290_000));
  await stops(() => { panel.clocks[1] = null; t.mock.timers.tick(300); });
  await stops(() => { delete panel.clocks[1]; t.mock.timers.tick(300); });
  // The same song, now from another tab, whose clock hasn't been read.
  await stops(() => panel.play({ lengthMs: 200_000 }, { tabId: 2, at: 2 }));
});

for (const length of [{ lengthMs: 200_000 }, {}]) {
  test(`the same song on another player keeps its words on the page, ${"lengthMs" in length ? "as long" : "with no length said"}`, async (t) => {
    const panel = await open(t, web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) }));
    const player = () => JSON.parse(panel.words.dataset["recording"] ?? "").tabId;
    panel.play(length);
    await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
    await settled();
    assert.equal(player(), 1);
    const drawn = [...panel.words.children];
    panel.play(length, { tabId: 2, at: 2 });
    await panel.shows(() => assert.equal(player(), 2));
    await settled();
    assert.ok(drawn.every((line, at) => line === panel.words.children[at]));
  });
}

test("another video of the same names is another recording, looked for by itself", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  const video = { host: "www.youtube.com", title: `Band - ${panel.title} (Official Video)`, album: "", lengthMs: 200_000 };
  // Each video's own words, timed for it, are asked for.
  const isAsked = (video: string) => known.asked.some(({ body }) => body.includes(video));
  panel.play({ ...video, videoId: "aaaaaaaaaaa" });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  assert.deepEqual([isAsked("aaaaaaaaaaa"), isAsked("bbbbbbbbbbb")], [true, false]);
  const drawn = panel.words.children[0];
  panel.play({ ...video, videoId: "bbbbbbbbbbb" });
  await panel.shows(() => {
    assert.deepEqual(panel.lines(), LINES);
    assert.notEqual(panel.words.children[0], drawn);
  });
  assert.ok(isAsked("bbbbbbbbbbb"));
});

test("a page no one sees asks no player where it is", async (t) => {
  const panel = await open(t, web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) }));
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const sent = t.mock.method(chrome.tabs, "sendMessage");
  panel.hide(true);
  panel.at(16_000, 200_000);
  await settled();
  assert.deepEqual([sent.mock.callCount(), panel.lit()], [0, undefined]);
  panel.hide(false);
  panel.at(16_000, 200_000);
  await panel.shows(() => assert.equal(panel.lit(), "Two"));
});

test("where a player was as the next song came lights no line of that one", async (t) => {
  const known = web(t, { [LRCLIB]: ({ url }) => {
    const title = new URL(url).searchParams.get("track_name") ?? "";
    return Response.json([{ ...sheetOf({ duration: 200, syncedLyrics: title === "Next" ? "[00:10.00]Uno\n[00:15.00]Dos" : WORDS }), trackName: title }]);
  } });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const { promise: late, resolve: answer } = Promise.withResolvers<PlayerPosition>();
  const position: PlayerPosition = { title: panel.title, artist: "Band", positionMs: 16_000, durationMs: 200_000, playing: true };
  panel.clocks[1] = late;
  t.mock.timers.tick(300);
  // The next one has the same length, and its words come before the player's answer.
  delete panel.clocks[1];
  panel.play({ title: "Next", lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Uno", "Dos"]));
  answer(position);
  await settled();
  assert.equal(panel.lit(), undefined);
  assert.equal(panel.words.classes.has("following"), false);
});

test("a line with no words is a gap between those that have some", async (t) => {
  const panel = await open(t, web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]One\n[00:15.00]\n[00:30.00]Three" }) }));
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.words.children.map(({ tag, textContent, className }) => [tag, textContent, className]), [["p", "One", ""], ["p", "", "gap"], ["p", "Three", ""]]));
});

test("only songs are shown and looked for, the one playing first", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.play({ host: "www.youtube.com", title: "My cat sleeping", artist: "Someone", album: "" }, { tabId: 2, at: 9 });
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(panel.message(), "lyricsNoSong");
  assert.deepEqual(known.asked, []);
  panel.play({ lengthMs: 200_000 }, { playing: false });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
});

test("an album that comes late can name another song, whose words are looked for then", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  const title = `Band - ${panel.title}`;
  const uploaded = { host: "soundcloud.com", title, artist: "Someone", album: "", lengthMs: 200_000 };
  panel.play(uploaded);
  await panel.shows(() => assert.deepEqual([panel.node("title").textContent, panel.lines()], [panel.title, LINES]));
  const isAsked = () => known.asked.some(({ url }) => url.startsWith(LRCLIB) && url.includes("Someone"));
  assert.equal(isAsked(), false);
  // With an album it's a release, named as it is.
  panel.play({ ...uploaded, album: "Album" });
  await panel.shows(() => assert.deepEqual([panel.node("title").textContent, isAsked()], [title, true]));
});

test("an album that comes late can say no one sings in the song", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000, album: "" });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const asked = looks(known);
  panel.play({ lengthMs: 200_000, album: "Album" });
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(looks(known), asked);
  known.answers = { [LRCLIB]: onLrclib({ duration: 200, instrumental: true }, { duration: 200, instrumental: true }), "https://": {} };
  panel.play({ lengthMs: 200_000, album: "Album (Instrumental)" });
  await panel.shows(() => assert.equal(panel.message(), "lyricsInstrumental"));
  assert.deepEqual(panel.lines(), []);
});

test("a length that comes late times the words, with no word lost meanwhile", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 295, syncedLyrics: "[00:12.00]One\n[00:17.00]Two\n[00:22.00]Three" }, { duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.play({});
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const drawn = [...panel.words.children];
  // By the player's clock, before its tab says so.
  panel.at(16_000, 200_000);
  await panel.shows(() => {
    panel.at(16_000, 200_000);
    assert.equal(panel.lit(), "Two");
  });
  assert.ok(panel.words.children.every((line, at) => line === drawn[at]), "the same words stay on the page");
});

test("a length that comes late picks the copy that says it's as long", async (t) => {
  const measured = "[00:12.00]Uno\n[00:17.00]Dos\n[00:22.00]Tres";
  const known = web(t, { [LRCLIB]: onLrclib({ syncedLyrics: WORDS }, { duration: 200, syncedLyrics: measured }) });
  const panel = await open(t, known);
  panel.play({});
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => {
    panel.at(16_000, 200_000);
    assert.deepEqual([panel.lines(), panel.lit()], [["Uno", "Dos", "Tres"], "Uno"]);
  });
  // Now that it's known, no more is asked.
  const asked = known.asked.length;
  panel.play({ lengthMs: 201_000 });
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(known.asked.length, asked);
});

test("a player that doesn't say how long its song is isn't left the words of another's", async (t) => {
  const measured = "[00:12.00]Uno\n[00:17.00]Dos\n[00:22.00]Tres";
  const known = web(t, { [LRCLIB]: onLrclib({ syncedLyrics: WORDS }, { duration: 200, syncedLyrics: measured }) });
  const panel = await open(t, known);
  panel.play({});
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  panel.play({ lengthMs: 200_000 }, { tabId: 2, at: 2 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Uno", "Dos", "Tres"]));
  panel.play({}, { at: 3 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  // Its own player stops saying it as it closes, which changes nothing.
  panel.play({ lengthMs: 200_000 }, { tabId: 2, at: 4 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Uno", "Dos", "Tres"]));
  panel.play({}, { tabId: 2, at: 5 });
  await settled();
  assert.deepEqual(panel.lines(), ["Uno", "Dos", "Tres"]);
});

for (const isWaiting of [true, false]) {
  test(`a length that comes ${isWaiting ? "before" : "after"} untimed words picks its recording's`, async (t) => {
    const answer = onLrclib({ duration: 400, plainLyrics: "Wrong\nOther" }, { duration: 200, plainLyrics: LINES.join("\n") });
    const { promise: waits, resolve: answers } = Promise.withResolvers<void>();
    const known = web(t, { [LRCLIB]: async () => { await waits; return Response.json(answer()); } });
    const panel = await open(t, known);
    panel.play({});
    await t.waitFor(() => assert.equal(looks(known), 1));
    if (isWaiting) panel.play({ lengthMs: 200_000 });
    answers();
    if (!isWaiting) {
      await panel.shows(() => assert.deepEqual(panel.lines(), ["Wrong", "Other"]));
      panel.play({ lengthMs: 200_000 });
    }
    await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
    // They say they're for one as long, so no more is asked.
    const asked = known.asked.length;
    panel.play({ lengthMs: 201_000 });
    await settled();
    assert.equal(known.asked.length, asked);
  });
}

test("a recording no one sings in doesn't keep another's words", async (t) => {
  const nothing = { response: { sections: [], docs: [] }, result: { songs: [] }, results: [], data: [] };
  const others = { "https://solr.sscdn.co/": () => new Response(`letras(${JSON.stringify(nothing)})`), "https://": nothing };
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }), ...others });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  // No one answers for the other recording, so there's nothing better than these to read.
  const asked = looks(known);
  known.answers = { "https://": () => new Response(null, { status: 500 }) };
  panel.play({ lengthMs: 300_000 });
  await panel.shows(() => assert.ok(looks(known) > asked));
  assert.deepEqual(panel.lines(), LINES);
  known.answers = { [LRCLIB]: onLrclib({ duration: 400, instrumental: true }, { duration: 400, instrumental: true }), ...others };
  panel.play({ lengthMs: 400_000 });
  await panel.shows(() => assert.equal(panel.message(), "lyricsInstrumental"));
  assert.deepEqual(panel.lines(), []);
});

for (const [kind, words] of Object.entries({ timed: { syncedLyrics: WORDS }, untimed: { plainLyrics: LINES.join("\n") } })) {
  test(`another recording can be one no one sings in, though the first's ${kind} words are shown`, async (t) => {
    const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, ...words }) });
    const panel = await open(t, known);
    panel.play({ lengthMs: 200_000 });
    await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
    known.answers = { [LRCLIB]: onLrclib({ duration: 400, instrumental: true }, { duration: 400, instrumental: true }), "https://": {} };
    panel.play({ lengthMs: 400_000 });
    await panel.shows(() => assert.equal(panel.message(), "lyricsInstrumental"));
    assert.deepEqual(panel.lines(), []);
  });
}

test("another recording can have words where the first had none", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, instrumental: true }, { duration: 200, instrumental: true }), "https://": {} });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.message(), "lyricsInstrumental"));
  known.answers = { [LRCLIB]: onLrclib({ duration: 400, syncedLyrics: WORDS }) };
  panel.play({ lengthMs: 400_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
});

for (const before of [undefined, 292_000]) {
  test(`the copy nearest the length is shown once it's known, after ${before}`, async (t) => {
    const nearest = "[00:10.00]Uno\n[00:15.00]Dos\n[00:18.00]Tres";
    const known = web(t, { [LRCLIB]: onLrclib({ duration: 292, syncedLyrics: WORDS }, { duration: 295, syncedLyrics: nearest }) });
    const panel = await open(t, known);
    panel.play(before === undefined ? {} : { lengthMs: before });
    await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
    panel.play({ lengthMs: 294_999 });
    await panel.shows(() => {
      panel.at(16_000, 294_999);
      assert.deepEqual([panel.lines(), panel.lit()], [["Uno", "Dos", "Tres"], "Dos"]);
    });
    // Said another way again, no more is asked.
    const asked = known.asked.length;
    panel.play({ lengthMs: 295_999 });
    await settled();
    assert.equal(known.asked.length, asked);
  });
}

test("a length that comes while the words are looked for picks among what was found, and asks nothing twice", async (t) => {
  const answer = onLrclib(
    { duration: 292, syncedLyrics: "[00:13.00]Sheet 292\n[00:19.00]End" },
    { duration: 295, syncedLyrics: "[00:10.00]Sheet 295\n[00:19.00]End" },
  );
  const { promise: waits, resolve: answers } = Promise.withResolvers<void>();
  const known = web(t, { [LRCLIB]: async () => { await waits; return Response.json(answer()); } });
  const panel = await open(t, known);
  panel.play({});
  await t.waitFor(() => assert.equal(looks(known), 1));
  panel.play({ lengthMs: 295_000 });
  await settled();
  // No site answers any more.
  known.answers = { [LRCLIB]: async () => { await waits; return new Response(null, { status: 503 }); } };
  answers();
  await panel.shows(() => {
    panel.at(14_500, 295_000);
    assert.deepEqual([panel.lines(), panel.lit()], [["Sheet 295", "End"], "Sheet 295"]);
  });
  assert.equal(looks(known), 1);
});

test("another recording's words aren't timed better before this one's are looked for", async (t) => {
  const { promise: waits, resolve: answers } = Promise.withResolvers<void>();
  /** What was shown each time better times were asked for. */
  const timed: string[][] = [];
  const known = web(t, { [LRCLIB]: async ({ url }) => {
    await waits;
    const title = new URL(url).searchParams.get("track_name") ?? "";
    // Their times are asked for under the bare name.
    if (!title.endsWith("Remix)")) {
      timed.push(panel.lines());
      return new Promise<Response>(() => {});
    }
    return Response.json([{ duration: 292, syncedLyrics: "[00:13.00]Sheet 292" }, { duration: 200, syncedLyrics: WORDS }].map((sheet) => ({ ...sheetOf(sheet), trackName: title })));
  } });
  const panel = await open(t, known);
  const title = `${panel.title} (2018 Remix)`;
  panel.play({ title });
  await t.waitFor(() => assert.ok(looks(known) > 0));
  panel.play({ title, lengthMs: 200_000 });
  await settled();
  answers();
  await panel.shows(() => assert.deepEqual(timed, [LINES]));
});

test("the better times found for a song's words are those it follows", async (t) => {
  const starting = (at: number) => LINES.map((line, index) => `[00:${at + index * 5}.00]${line}`).join("\n");
  const known = web(t, { [LRCLIB]: ({ url }) => {
    const title = new URL(url).searchParams.get("track_name") ?? "";
    // Under the bare name, two copies agree with each other and not with the remix's own.
    const sheets = title.endsWith("Remix)") ? [WORDS] : [starting(18), starting(19)];
    return Response.json(sheets.map((syncedLyrics) => ({ ...sheetOf({ duration: 200, syncedLyrics }), trackName: title })));
  } });
  const panel = await open(t, known);
  const title = `${panel.title} (2018 Remix)`;
  panel.play({ title, lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  await panel.shows(() => {
    panel.at(22_000, 200_000, { title });
    assert.equal(panel.lit(), "One");
  });
});

test("lines that don't say how long their recording is follow no other", async (t) => {
  const answer = onLrclib({ syncedLyrics: WORDS });
  const known = web(t, { [LRCLIB]: answer });
  const panel = await open(t, known);
  const isLit = async (lengthMs: number, line: string | undefined) => {
    panel.at(16_000, lengthMs);
    await panel.shows(() => assert.deepEqual([panel.lines(), panel.lit()], [LINES, line]));
  };
  // Looked up before anyone says how long it is, they're the first recording's that they fit.
  panel.play({});
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const { promise: waits, resolve: answers } = Promise.withResolvers<void>();
  known.answers = { [LRCLIB]: async () => { await waits; return Response.json(answer()); }, "https://": () => new Response(null, { status: 500 }) };
  panel.play({ lengthMs: 200_000 });
  await isLit(200_000, "Two");
  // Another of the same names plays in the tab, and its own words are still looked for.
  panel.play({ lengthMs: 400_000 });
  await settled();
  await isLit(400_000, undefined);
  await settled();
  assert.equal(panel.lit(), undefined);
  assert.equal(panel.words.classes.has("following"), false);
  answers();
  await panel.shows(() => {
    panel.at(16_000, 400_000);
    assert.equal(panel.lit(), "Two");
  });
});

test("a player whose length moves little by little is followed no farther than its recording's", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 295_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  for (const [lengthMs, line] of [[297_000, "Two"], [299_000, undefined], [301_000, undefined], [298_000, "Two"]] as const) {
    await panel.shows(() => {
      panel.at(16_000, lengthMs);
      assert.equal(panel.lit(), line, `${lengthMs}`);
    });
    await settled();
  }
  assert.equal(looks(known), 1);
});

test("a length said a little otherwise picks the copy that's nearer then", async (t) => {
  const longer = "[00:10.00]Uno\n[00:15.00]Dos\n[00:18.00]Tres";
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }, { duration: 204, syncedLyrics: longer }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 202_400 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Uno", "Dos", "Tres"]));
  panel.play({ lengthMs: 201_500 });
  await panel.shows(() => {
    panel.at(16_000, 201_500);
    assert.deepEqual([panel.lines(), panel.lit()], [LINES, "Two"]);
  });
  assert.equal(looks(known), 1);
});

test("a length that comes while the words are looked for shows those kept for it at once", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  panel.play({ title: "Other" });
  await panel.shows(() => assert.notEqual(panel.message(), ""));
  // From here no site ever answers.
  const asked = looks(known);
  known.answers = { "https://": () => Promise.withResolvers<Response>().promise };
  panel.play({});
  await t.waitFor(() => assert.equal(looks(known), asked + 1));
  assert.deepEqual(panel.lines(), []);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => {
    panel.at(16_000, 200_000);
    assert.deepEqual([panel.lines(), panel.lit()], [LINES, "Two"]);
  });
  assert.equal(looks(known), asked + 1);
});

test("offline, another recording's words are only read, though they don't say how long theirs is", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => {
    panel.at(16_000, 200_000);
    assert.deepEqual([panel.lines(), panel.lit()], [LINES, "Two"]);
  });
  panel.network(false);
  const lent = async (lengthMs: number) => {
    panel.play({ title: "Other" });
    await panel.shows(() => assert.equal(panel.message(), "lyricsOffline"));
    panel.play({ lengthMs });
    await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
    panel.at(16_000, lengthMs);
    await new Promise<void>((resolve) => setImmediate(resolve));
    return panel.lit();
  };
  const asked = looks(known);
  assert.equal(await lent(400_000), undefined);
  // LRCLIB isn't busy, so it isn't waited for: it's asked twice at most for each of the two songs, not ten times.
  assert.ok(looks(known) - asked <= 4);
  assert.equal(await lent(201_000), "Two");
});

test("another recording's words with no times, read offline, are looked for again once back", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, plainLyrics: "One\nTwo" }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["One", "Two"]));
  panel.network(false);
  panel.play({ title: "Other" });
  await panel.shows(() => assert.equal(panel.message(), "lyricsOffline"));
  panel.play({ lengthMs: 400_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["One", "Two"]));
  known.answers = { [LRCLIB]: onLrclib({ duration: 400, syncedLyrics: "[00:10.00]Four" }) };
  panel.network(true);
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Four"]));
});

for (const [kind, sheet, isAsked, lit] of [
  ["with no times", { plainLyrics: "One\nTwo\nThree" }, false, undefined],
  ["with times", { syncedLyrics: WORDS }, true, "Two"],
  ["with another recording's times", { duration: 292, syncedLyrics: WORDS }, true, undefined],
] as const) {
  test(`a player is ${isAsked ? "" : "not "}asked where it is for words ${kind}, nor is a site again when it says the length the tab said`, async (t) => {
    const known = web(t, { [LRCLIB]: onLrclib(sheet), "https://": () => Promise.reject(new TypeError("Failed to fetch")) });
    const panel = await open(t, known);
    panel.play({ lengthMs: 200_000 });
    await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
    await settled();
    const [before, sent] = [known.asked.length, t.mock.method(chrome.tabs, "sendMessage")];
    panel.at(16_000, 200_000);
    await settled();
    assert.deepEqual([sent.mock.callCount() > 0, panel.lit(), known.asked.length - before], [isAsked, lit, 0]);
  });
}

test("back online with nothing playing, nothing is looked for", async (t) => {
  const known = web(t);
  const panel = await open(t, known);
  panel.network(false);
  panel.network(true);
  await settled();
  assert.deepEqual([panel.message(), known.asked], ["lyricsNoSong", []]);
});

test("a song's own words aren't looked for again once back", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }), "https://": () => Promise.reject(new TypeError("Failed to fetch")) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  await settled();
  const before = known.asked.length;
  panel.network(false);
  panel.network(true);
  await settled();
  assert.equal(known.asked.length, before);
});

test("a player that's closing no longer says how long its song is, which stays known", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 400, syncedLyrics: "[00:10.00]Four" }, { duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.network(false);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.message(), "lyricsOffline"));
  panel.play({});
  await settled();
  panel.network(true);
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
});

test("offline, a length said a little otherwise still gets its own recording's words", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }, { duration: 300, syncedLyrics: "[00:10.00]Uno\n[00:15.00]Dos" }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  panel.play({ title: "Other" });
  panel.play({ lengthMs: 300_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Uno", "Dos"]));
  panel.play({ title: "Other" });
  panel.network(false);
  panel.play({ lengthMs: 201_000 });
  await panel.shows(() => {
    panel.at(16_000, 201_000);
    assert.deepEqual([panel.lines(), panel.lit()], [LINES, "Two"]);
  });
});

test("a length corrected by a second gets the copy that still follows it", async (t) => {
  const longer = "[00:12.00]Uno\n[00:15.00]Dos\n[00:18.00]Tres";
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 197, syncedLyrics: WORDS }, { duration: 204, syncedLyrics: longer }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const asked = known.asked.length;
  // Still as long as the copy that's shown.
  panel.play({ lengthMs: 199_000 });
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(known.asked.length, asked);
  panel.play({ lengthMs: 201_000 });
  await panel.shows(() => {
    panel.at(16_000, 201_000);
    assert.deepEqual([panel.lines(), panel.lit()], [["Uno", "Dos", "Tres"], "Dos"]);
  });
});

test("a preview's words are read whole, and follow once the whole song plays", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: `${WORDS}\n[03:00.00]End` }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 30_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), [...LINES, "End"]));
  panel.at(16_000, 30_000);
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.equal(panel.lit(), undefined);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => {
    panel.at(16_000, 200_000);
    assert.equal(panel.lit(), "Two");
  });
});

// Those that say how long their recording is are the song's. The others follow it, and are looked for again.
for (const [name, duration, isAsked] of [["those that say it's theirs", 200, false], ["those that don't say", undefined, true]] as const) {
  test(`the whole song's words found for half a minute of it stay when no better are found: ${name}`, async (t) => {
    const known = web(t, { [LRCLIB]: onLrclib({ ...(duration === undefined ? {} : { duration }), syncedLyrics: `${WORDS}\n[03:00.00]End` }) });
    const panel = await open(t, known);
    panel.play({ lengthMs: 30_000 });
    await panel.shows(() => assert.deepEqual(panel.lines(), [...LINES, "End"]));
    const asked = known.asked.length;
    known.answers = isAsked ? {} : { [LRCLIB]: onLrclib({ plainLyrics: "Other" }) };
    panel.play({ lengthMs: 200_000 });
    await settled();
    panel.at(16_000, 200_000);
    await settled();
    assert.deepEqual([panel.lines(), panel.lit(), known.asked.length > asked], [[...LINES, "End"], "Two", isAsked]);
  });
}

test("offline it says so, keeps what it has, and looks again once back", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known);
  panel.network(false);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.message(), "lyricsOffline"));
  panel.network(true);
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  const before = known.asked.length;
  panel.network(false);
  panel.network(true);
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.deepEqual(panel.lines(), LINES);
  assert.equal(known.asked.length, before, "words that follow the song need no other look");
  // Another song and back: they're still known, though no one can be asked.
  panel.play({ title: "Other" });
  panel.network(false);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
});

test("when no site answers it offers to try again", async (t) => {
  const known = web(t, { "https://": () => new Response(null, { status: 500 }) });
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  assert.equal(panel.node("action").hidden, true);
  await panel.shows(() => assert.equal(panel.message(), "lyricsUnavailable"));
  assert.deepEqual([panel.node("action").hidden, panel.node("action").textContent], [false, "lyricsRetry"]);
  known.answers = { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) };
  panel.node("action").click();
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  assert.equal(panel.node("action").hidden, true);
});

test("tried again, it asks the sites that answered too", async (t) => {
  const netease = "https://music.163.com/";
  const known = web(t, { [netease]: () => new Response(null, { status: 404 }), "https://": () => new Response(null, { status: 500 }) });
  const asks = () => known.asked.filter(({ url }) => url.startsWith(netease)).length;
  const panel = await open(t, known);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.message(), "lyricsUnavailable"));
  const before = asks();
  assert.ok(before > 0);
  panel.node("action").click();
  await panel.shows(() => assert.equal(panel.message(), "lyricsUnavailable"));
  assert.equal(asks(), 2 * before);
});

test("a song with no words says why", async (t) => {
  const nothing = { response: { sections: [], docs: [] }, result: { songs: [] }, results: [], data: [] };
  const known = web(t, { [LRCLIB]: onLrclib({ instrumental: true }), "https://solr.sscdn.co/": () => new Response(`letras(${JSON.stringify(nothing)})`), "https://": nothing });
  const panel = await open(t, known);
  panel.play({ title: "Pier" });
  await panel.shows(() => assert.equal(panel.message(), "lyricsNone"));
  panel.play({});
  await panel.shows(() => assert.equal(panel.message(), "lyricsInstrumental"));
});

test("the next song takes the place of a look still under way", async (t) => {
  const { promise: slow, resolve: answer } = Promise.withResolvers<Response>();
  const known = web(t, { [LRCLIB]: () => slow, "https://": () => slow });
  const panel = await open(t, known);
  panel.play({ title: "Slow" });
  await panel.shows(() => assert.ok(looks(known) > 0));
  assert.equal(panel.node("skeleton").hidden, false);
  known.answers = { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) };
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  answer(Response.json([{ ...sheetOf({ plainLyrics: "Late" }), trackName: "Slow" }]));
  await new Promise<void>((resolve) => setImmediate(resolve));
  assert.deepEqual(panel.lines(), LINES);
  assert.equal(panel.node("title").textContent, `Song ${opened}`);
});

test("the next song is looked for once, though better times were still looked for the last one's words", async (t) => {
  /** What was asked for each name. */
  const names: string[] = [];
  const known = web(t, { [LRCLIB]: ({ url }) => {
    const title = new URL(url).searchParams.get("track_name") ?? "";
    names.push(title);
    // Its words come; their times are asked for under the bare name, and never do.
    if (title === "Kite") return new Promise<Response>(() => {});
    return Response.json([{ ...sheetOf({ duration: 200, syncedLyrics: WORDS }), trackName: title }]);
  } });
  const panel = await open(t, known);
  const asks = (title: string) => names.filter((name) => name === title).length;
  panel.play({ title: "Kite (2018 Remix)", lengthMs: 200_000 });
  await panel.shows(() => assert.ok(asks("Kite") > 0));
  assert.deepEqual(panel.lines(), LINES);
  // Back online, the words shown are good, and the look for their times goes on.
  panel.network(false);
  panel.network(true);
  await settled();
  assert.equal(asks("Kite"), 1);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.node("title").textContent, panel.title));
  await panel.shows(() => assert.ok(asks(panel.title) > 0));
  await settled();
  await settled();
  assert.deepEqual(panel.lines(), LINES);
  assert.equal(asks(panel.title), 1);
});

test("lines are shown in Latin letters where they can be, once that's turned on", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]사랑해\n[00:15.00]Baby\n[00:20.00]" }) });
  const panel = await open(t, known);
  assert.equal(panel.node("latin").hidden, true);
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.lines()[0], "사랑해"));
  assert.deepEqual([panel.node("latin").hidden, panel.node("latin").attributes["aria-pressed"]], [false, "false"]);
  assert.deepEqual(panel.layersUnder().slice(0, 2), [[], []]);
  assert.ok(panel.words.children[0]?.classes.has("korean"));
  panel.node("latin").click();
  assert.deepEqual(panel.layersUnder().slice(0, 2), [["saranghae"], []]);
  assert.equal(panel.words.children[0]?.children[0]?.className, "layer latin");
  assert.deepEqual([panel.browser.saved, panel.node("latin").attributes["aria-pressed"]], [[{ latin: true }], "true"]);
  // Turned off in another window.
  panel.turn({ latin: { newValue: false } });
  assert.deepEqual(panel.layersUnder().slice(0, 2), [[], []]);
});

test("a layer turned on in another window while the panel starts stays on", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]사랑해" }) });
  const panel = await open(t, known, { layers: { latin: false }, meanwhile: { latin: { newValue: true } } });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["saranghae"]]));
  assert.equal(panel.node("latin").attributes["aria-pressed"], "true");
});

// Before any other with a Japanese song, as the dictionary opens once.
test("only a Japanese song opens the dictionary, and it has its words before that", async (t) => {
  const sing = (title: string, syncedLyrics: string) => {
    known.answers = { [LRCLIB]: [{ ...sheetOf({ duration: 200, syncedLyrics }), trackName: title }] };
    panel.play({ title, lengthMs: 200_000 });
  };
  const opens = t.mock.method(Japanese, "open");
  const [fails, arrives] = [Promise.withResolvers<void>(), Promise.withResolvers<void>()];
  const known = Object.assign(web(t), { dictionary: fails.promise });
  // The browser never says what language they're in, which their readings don't wait for.
  const panel = await open(t, known, { layers: { latin: true }, sung: () => new Promise(() => {}) });
  const shown = () => [panel.over(), panel.node("readings").hidden, panel.node("readings").textContent];
  const korean = [["사랑해|saranghae"], true, ""];
  sing("Korean", "[00:10.00]사랑해");
  await panel.shows(() => assert.deepEqual(shown(), korean));
  sing("Late", "[00:10.00]君が明ける");
  await panel.shows(() => assert.deepEqual(shown(), [["君が明ける"], true, ""]));
  panel.node("readings").click();
  assert.deepEqual(shown(), [["君が明ける"], true, ""]);
  // By the time it can't be had another song plays, which keeps what it has.
  sing("Korean again", "[00:10.00]사랑해");
  await panel.shows(() => assert.deepEqual(shown(), korean));
  fails.reject(new TypeError("Failed to fetch"));
  await settled();
  assert.deepEqual(shown(), korean);
  // The next one tries again, and so does the one after it when what comes is no dictionary.
  assert.equal(opens.mock.callCount(), 0);
  opens.mock.mockImplementationOnce(() => undefined);
  known.dictionary = Promise.resolve();
  sing("Damaged", "[00:10.00]夜が明ける");
  await panel.shows(() => assert.deepEqual([shown(), opens.mock.callCount()], [[["夜が明ける"], true, ""], 1]));
  await settled();
  known.dictionary = arrives.promise;
  sing("Late again", "[00:10.00]君が明ける");
  await panel.shows(() => assert.deepEqual(shown(), [["君が明ける"], true, ""]));
  await settled();
  assert.equal(opens.mock.callCount(), 1);
  arrives.resolve();
  await panel.shows(() => assert.deepEqual(shown(), [["君:きみ|が|明:あ|ける|kimi ga akeru"], false, "あ"]));
  assert.equal(opens.mock.callCount(), 2);
});

test("a line as long as any that's read shows, and a longer one is only itself", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: `[00:10.00]${"我".repeat(20_000)}` }) });
  const panel = await open(t, known, { layers: { readings: true } });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.words.children[0]?.children.length, 20_000));
  known.answers = { [LRCLIB]: [{ ...sheetOf({ duration: 200, syncedLyrics: `[00:10.00]${"我".repeat(20_001)}` }), trackName: "Longer" }] };
  panel.play({ title: "Longer", lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual([panel.lines()[0]?.length, panel.node("readings").hidden], [20_001, true]));
  assert.equal(panel.words.children[0]?.children.length, 0);
});

test("kana are shown over a Japanese song's kanji, once that's turned on", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]君が明ける\n[00:15.00]Baby" }) });
  const panel = await open(t, known, { layers: { latin: true } });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["kimi ga akeru"], []]));
  const button = panel.node("readings");
  assert.deepEqual([button.hidden, button.textContent, button.attributes["aria-pressed"]], [false, "あ", "false"]);
  assert.deepEqual(panel.over(), ["君が明ける|kimi ga akeru", "Baby"]);
  button.click();
  assert.deepEqual([panel.over(), button.attributes["aria-pressed"]], [["君:きみ|が|明:あ|ける|kimi ga akeru", "Baby"], "true"]);
  assert.deepEqual([panel.lines(), panel.browser.saved], [["君が明ける", "Baby"], [{ readings: true }]]);
  const [part] = panel.words.children[0]?.children ?? [];
  const reading = part?.children[0];
  // It isn't the song's, so it's not read aloud.
  assert.deepEqual([part?.tag, reading?.tag, reading?.attributes["aria-hidden"]], ["ruby", "rt", "true"]);
  const opens = t.mock.method(Japanese, "open");
  known.answers = { [LRCLIB]: [{ ...sheetOf({ duration: 200, syncedLyrics: "[00:10.00]夜だ" }), trackName: "Kana again" }] };
  panel.play({ title: "Kana again", lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.over(), ["夜:よる|だ|yoru da"]));
  assert.equal(opens.mock.callCount(), 0, "it's open already");
  panel.turn({ readings: { newValue: false } });
  assert.deepEqual(panel.over(), ["夜だ|yoru da"]);
});

const TRANSLATED = { [GOOGLE]: ({ body }: { body: string }) => new URLSearchParams(body).getAll("q").map((line) => [`<${line}>`, "es"]) };

test("lines are translated once that's turned on, and not again", async (t) => {
  const known = web(t, { ...TRANSLATED, [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known, { sung: "es" });
  const sent = () => known.asked.filter(({ url }) => url.startsWith(GOOGLE)).length;
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.node("translate").hidden, false));
  assert.equal(panel.node("latin").hidden, true, "they're in Latin letters already");
  assert.equal(sent(), 0, "nothing is sent until someone asks");
  assert.equal(panel.node("translate").attributes["aria-pressed"], "false");
  panel.node("translate").click();
  assert.deepEqual([panel.node("translate").attributes["aria-pressed"], panel.node("translate").attributes["aria-busy"]], ["true", "true"]);
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), LINES.map((line) => [`<${line}>`])));
  const translation = panel.words.children[0]?.children[0];
  assert.deepEqual([translation?.lang, translation?.className, panel.node("translate").attributes["aria-busy"]], ["en-US", "layer translation", "false"]);
  const before = sent();
  panel.node("translate").click();
  assert.deepEqual(panel.layersUnder(), [[], [], []]);
  panel.node("translate").click();
  assert.deepEqual(panel.layersUnder(), LINES.map((line) => [`<${line}>`]));
  assert.equal(panel.node("translate").attributes["aria-busy"], "false");
  assert.equal(sent(), before);
  assert.deepEqual(panel.browser.saved, [{ translate: true }, { translate: false }, { translate: true }]);
  // The tool goes with the words.
  panel.close(1);
  await panel.shows(() => assert.equal(panel.message(), "lyricsNoSong"));
  assert.equal(panel.node("translate").hidden, true);
});

test("a layer turned on while the lines are translated has them asked for once", async (t) => {
  const { promise: late, resolve: answer } = Promise.withResolvers<Response>();
  const known = web(t, { [GOOGLE]: () => late, [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]기다려\n[00:15.00]보고 싶어" }) });
  const panel = await open(t, known, { sung: "ko", layers: { translate: true } });
  const sent = () => known.asked.filter(({ url }) => url.startsWith(GOOGLE)).length;
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(sent(), 1));
  panel.node("latin").click();
  await settled();
  assert.equal(sent(), 1);
  answer(Response.json([["Wait", "ko"], ["I miss you", "ko"]]));
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["gidaryeo", "Wait"], ["bogo sipeo", "I miss you"]]));
});

test("a song in the reader's own language is sent to no one", async (t) => {
  const known = web(t, { ...TRANSLATED, [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known, { sung: "es", language: "es-AR", layers: { translate: true } });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  await new Promise<void>((resolve) => setTimeout(resolve, 50));
  assert.equal(panel.node("translate").hidden, true);
  assert.ok(!known.asked.some(({ url }) => url.startsWith(GOOGLE)));
});

test("a translation that fails says so and can be asked again", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]Uno\n[00:15.00]Dos" }) });
  const panel = await open(t, known, { sung: "es", layers: { translate: true } });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.node("translate-failed").hidden, false));
  assert.equal(panel.node("translate-problem").textContent, "lyricsTranslationFailed");
  known.answers = { ...known.answers, ...TRANSLATED };
  panel.node("translate-failed").click();
  assert.equal(panel.node("translate").focused, true);
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["<Uno>"], ["<Dos>"]]));
  assert.equal(panel.node("translate-failed").hidden, true);
});

test("offline a translation waits for the network", async (t) => {
  const known = web(t, { ...TRANSLATED, [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]Tres\n[00:15.00]Cuatro" }) });
  const panel = await open(t, known, { sung: "es" });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.node("translate").hidden, false));
  panel.network(false);
  panel.node("translate").click();
  assert.deepEqual([panel.node("translate-failed").hidden, panel.node("translate-problem").textContent], [false, "lyricsOffline"]);
  panel.network(true);
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["<Tres>"], ["<Cuatro>"]]));
  assert.equal(panel.node("translate-failed").hidden, true);
});

test("turning the translation off gives up the one under way", async (t) => {
  const { promise: never } = Promise.withResolvers<Response>();
  const known = web(t, { [GOOGLE]: () => never, [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]Cinco\n[00:15.00]Seis" }) });
  const panel = await open(t, known, { sung: "es", layers: { translate: true } });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.node("translate").attributes["aria-busy"], "true"));
  panel.node("translate").click();
  assert.equal(panel.node("translate").attributes["aria-busy"], "false");
  known.answers = { ...known.answers, ...TRANSLATED };
  panel.node("translate").click();
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["<Cinco>"], ["<Seis>"]]));
});

test("what's asked for one song's words is never shown under the next one's", async (t) => {
  const { promise: late, resolve: answer } = Promise.withResolvers<Response>();
  const { promise: slow, resolve: tell } = Promise.withResolvers<string>();
  const languages = [slow];
  const known = web(t, { [GOOGLE]: () => late, [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]Siete\n[00:15.00]Ocho" }) });
  const panel = await open(t, known, { sung: () => languages.shift() ?? Promise.resolve("es"), layers: { translate: true } });
  // The next song comes while the browser still tells the language of the first one's words.
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Siete", "Ocho"]));
  const next = (title: string, line: string) => {
    known.answers = { ...known.answers, [LRCLIB]: [{ ...sheetOf({ duration: 200, syncedLyrics: `[00:10.00]${line}` }), trackName: title }] };
    panel.play({ title, lengthMs: 200_000 });
  };
  next("Second", "Nueve");
  await panel.shows(() => assert.equal(panel.node("translate").attributes["aria-busy"], "true"));
  tell("es");
  // And the one after it while the second one's are translated.
  known.answers = { ...known.answers, ...TRANSLATED };
  next("Third", "Diez");
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["<Diez>"]]));
  answer(Response.json([["<Nueve>", "es"]]));
  await new Promise<void>((resolve) => setTimeout(resolve, 50));
  assert.deepEqual([panel.lines(), panel.layersUnder()], [["Diez"], [["<Diez>"]]]);
});

test("the language of one song's words says nothing of the next one's", async (t) => {
  const { promise: slow, resolve: tell } = Promise.withResolvers<string>();
  const languages = [slow];
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]Quince" }) });
  const panel = await open(t, known, { sung: () => languages.shift() ?? Promise.resolve("en") });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Quince"]));
  known.answers = { [LRCLIB]: [{ ...sheetOf({ duration: 200, syncedLyrics: "[00:10.00]Sixteen" }), trackName: "Fourth" }] };
  panel.play({ title: "Fourth", lengthMs: 200_000 });
  await panel.shows(() => assert.deepEqual(panel.lines(), ["Sixteen"]));
  await settled();
  tell("es");
  await settled();
  assert.equal(panel.node("translate").hidden, true);
});

test("words that turn out to be in the reader's language are left as they are", async (t) => {
  const languages: (string | undefined)[] = [undefined];
  const known = web(t, { ...TRANSLATED, [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]Once\n[00:15.00]Doce" }) });
  const panel = await open(t, known, { sung: async () => (languages.length > 0 ? languages.shift() : "en") });
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.node("translate").hidden, false));
  panel.node("translate").click();
  await panel.shows(() => assert.equal(panel.node("translate").hidden, true));
  assert.deepEqual(panel.layersUnder(), [[], []]);
  assert.ok(!known.asked.some(({ url }) => url.startsWith(GOOGLE)));
});

test("a translation the network goes away from waits for it", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]Trece\n[00:15.00]Catorce" }) });
  const panel = await open(t, known, { sung: "es" });
  known.answers[GOOGLE] = async () => {
    panel.network(false);
    throw new TypeError("Failed to fetch");
  };
  panel.play({ lengthMs: 200_000 });
  await panel.shows(() => assert.equal(panel.node("translate").hidden, false));
  panel.node("translate").click();
  await panel.shows(() => assert.equal(panel.node("translate-failed").hidden, false));
  assert.equal(panel.node("translate-problem").textContent, "lyricsOffline");
  known.answers = { ...known.answers, ...TRANSLATED };
  panel.network(true);
  await panel.shows(() => assert.deepEqual(panel.layersUnder(), [["<Trece>"], ["<Catorce>"]]));
});

test("without leave to read the music sites it asks for it", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: WORDS }) });
  const panel = await open(t, known, { access: false });
  assert.deepEqual([panel.message(), panel.node("action").textContent], ["optionsAccess", "optionsAllow"]);
  panel.play({ lengthMs: 200_000 });
  panel.node("action").click();
  await panel.shows(() => assert.deepEqual(panel.lines(), LINES));
  panel.node("settings").click();
  assert.deepEqual(panel.browser.saved, [{ options: true }]);
});

test("leave to read the music sites can be given and taken in the browser's settings", async (t) => {
  const known = web(t, { [LRCLIB]: onLrclib({ duration: 200, syncedLyrics: "[00:10.00]사랑해" }) });
  const panel = await open(t, known, { access: false });
  panel.play({ lengthMs: 200_000 });
  panel.allow(true);
  await panel.shows(() => assert.deepEqual([panel.lines(), panel.node("latin").hidden], [["사랑해"], false]));
  panel.allow(false);
  await panel.shows(() => assert.equal(panel.message(), "optionsAccess"));
  assert.deepEqual([panel.lines(), panel.node("latin").hidden], [[], true]);
});
