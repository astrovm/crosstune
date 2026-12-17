// A song named only in signs or emoji, such as "🖤", still has its take said by the album, as one in words does.
import assert from "node:assert/strict";
import { test } from "node:test";
import { sameVersion } from "../src/names.ts";

test("a live take of a song named in emoji is found on the live album", () => {
  // LRCLIB lists the track bare and leaves "Live" to the album, as it does for "Song (Live)".
  assert.equal(sameVersion("Song (Live)", "Song", "Live at Wembley"), true);
  assert.equal(sameVersion("🖤 (Live)", "🖤", "Live at Wembley"), true);
  assert.equal(sameVersion("÷ (Acoustic)", "÷", "Acoustic Sessions"), true);
  // An album that says nothing of the take still leaves it unsaid.
  assert.equal(sameVersion("🖤 (Live)", "🖤", "Midnight"), false);
});
