import assert from "node:assert/strict";
import { test } from "node:test";
import { viewOf, type ViewInput } from "../src/panelview.ts";

const base: ViewInput = { access: true, online: true, hasSong: true, outcome: "words" };

test("every state shows one thing, the most pressing", () => {
  assert.equal(viewOf({ ...base, access: false }), "access");
  assert.equal(viewOf({ ...base, hasSong: false, outcome: undefined }), "noSong");
  assert.equal(viewOf({ ...base, hasSong: false, outcome: undefined, online: false }), "noSong");
  assert.equal(viewOf({ ...base, outcome: undefined }), "loading");
  for (const outcome of ["words", "none", "instrumental", "unavailable"] as const) assert.equal(viewOf({ ...base, outcome }), outcome);
});

test("offline, what's already found stays; anything else says it's offline", () => {
  for (const outcome of ["words", "none", "instrumental"] as const) assert.equal(viewOf({ ...base, online: false, outcome }), outcome);
  assert.equal(viewOf({ ...base, online: false, outcome: undefined }), "offline");
  assert.equal(viewOf({ ...base, online: false, outcome: "unavailable" }), "offline");
});
