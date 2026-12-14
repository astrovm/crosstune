import assert from "node:assert/strict";
import { test } from "node:test";
import { runInNewContext } from "node:vm";
import { anotherAlbumTake, bandName, withoutFeaturing } from "../src/names.ts";

test("a short or incomplete credit never leaves the search scanning the same letters", () => {
  // A synchronous scan can block the event loop, including the test runner's timeout.
  // Only this fixed call runs in the context. The titles stay arguments to the parser.
  const check = () => {
    assert.equal(anotherAlbumTake("", "Song"), false);
    assert.equal(anotherAlbumTake("Record", "My Song"), false);
    assert.equal(anotherAlbumTake("Record (Live)", "My Song"), true);
    assert.equal(bandName("AC/DC (feat. Guest)"), "AC/DC");
    assert.equal(bandName("AC/DC (feat. " + "Guest, ".repeat(128) + "Guest"), undefined);
    assert.equal(withoutFeaturing("Song feat. Guest"), "Song");
    assert.equal(withoutFeaturing("𝐌𝐲 𝐒𝐨𝐧𝐠 feat. Guest - Live"), "𝐌𝐲 𝐒𝐨𝐧𝐠 - Live");
  };
  runInNewContext("check()", { check }, { timeout: 2_000 });
});
