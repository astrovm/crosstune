import assert from "node:assert/strict";
import { test } from "node:test";
import { SITES, clickAvailable, noteLine, sitesToTry, songOnTab, type Highlight } from "../scripts/site-check.ts";
import { serviceOf, services } from "../scripts/node-core.ts";
import { tabKey } from "../src/song.ts";

const SERVICES = services().map(({ id }) => id);
const target = { tabId: 7, host: "open.spotify.com", title: "Africa", artist: "Toto", album: "", at: 1, playing: true };
const other = { ...target, tabId: 8, at: 2, playing: false };
const tabs = { [tabKey(7)]: target, [tabKey(8)]: other };

test("another tab cannot supply the result even when it names the same song", () => {
  assert.equal(songOnTab(tabs, 8, target), null);
  assert.equal(songOnTab({ [tabKey(8)]: other }, 7, target), null);
  assert.equal(songOnTab({}, 7, target), null);
});

test("the panel picks the player over a newer paused tab and must already show its song", () => {
  assert.equal(songOnTab(tabs, 7, target), target);
  assert.equal(songOnTab(tabs, 7, { ...target, title: "Rosanna" }), null);
  assert.equal(songOnTab(tabs, 7, { ...target, artist: "Cover" }), null);
});

test("a blocked click is never reported as a start", async () => {
  const blocked = async () => { throw new Error("covered by a banner"); };
  assert.equal(await clickAvailable(["play"], blocked), null);
  assert.equal(await clickAvailable(["hidden", "covered", "works"], async (selector) => {
    if (selector === "covered") return blocked();
    return selector === "works";
  }), "works");
});

test("Apple's song action offers Play before the preview, with no album or global Play button", async () => {
  const selectors = SITES["applemusic"]?.play ?? [];
  const play = 'main button[data-testid="click-action"]:has(:text-is("Play"))';
  const preview = 'main button[data-testid="click-action"]:has(:text-is("Preview"))';
  assert.equal(await clickAvailable(selectors, async () => true), play);
  assert.equal(await clickAvailable(selectors, async (s) => s !== play), preview);
  assert.equal(await clickAvailable(selectors, async (s) => s !== play && s !== preview), null);
});

test("site checks never accept tracking and select the Amazon track rather than album Play", () => {
  assert.deepEqual(SITES["deezer"]?.consent, ['[data-testid="gdpr-btn-refuse-all"]']);
  assert.deepEqual(SITES["soundcloud"]?.consent, ["#onetrust-reject-all-handler"]);
  assert.deepEqual(SITES["youtube"]?.consent, ['button:has-text("Reject all")']);
  assert.deepEqual(SITES["amazonmusic"]?.play, [
    'button[aria-label="Africa"]',
    'music-text-row:has([role="button"][aria-label="Africa"]) button[aria-label="Play"]',
    '[role="button"][aria-label="Africa"]',
  ]);
});

test("two different lines count only when the player advances", () => {
  const lit: Highlight[] = [];
  const playing = { positionMs: 1000, playing: true };
  noteLine(lit, "First", null);
  noteLine(lit, "First", { ...playing, playing: false });
  noteLine(lit, "", playing);
  assert.deepEqual(lit, []);
  noteLine(lit, "First", playing);
  noteLine(lit, "Other", playing);
  noteLine(lit, "Earlier", { ...playing, positionMs: 900 });
  noteLine(lit, "First", { ...playing, positionMs: 2000 });
  assert.deepEqual(lit, [{ text: "First", at: 1000 }]);
  noteLine(lit, "Next", { ...playing, positionMs: 3000 });
  assert.deepEqual(lit, [{ text: "First", at: 1000 }, { text: "Next", at: 3000 }]);
});

test("every site has its own song link and only the two YouTube players use autoplay", () => {
  assert.deepEqual(Object.keys(SITES).sort(), [...SERVICES].sort());
  for (const [name, site] of Object.entries(SITES)) {
    // Amazon Music only plays: its links are never read.
    assert.equal(serviceOf(site.url) ?? "amazonmusic", name);
    assert.equal(site.play.length === 0, name === "youtube" || name === "youtubemusic");
    for (const selector of site.play) assert.match(selector, /play|preview|Africa/i);
  }
});

test("the command defaults to every player, preserves the requested order and rejects inherited keys", () => {
  assert.deepEqual(sitesToTry([]).sort(), [...SERVICES].sort());
  assert.deepEqual(sitesToTry(["deezer", "spotify"]), ["deezer", "spotify"]);
  assert.throws(() => sitesToTry(["spotify", "constructor"]), /No site "constructor": spotify, applemusic/);
});
