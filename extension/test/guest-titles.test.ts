// Where a guest in a title ends, beside wide brackets, dashes and tags, as the app's SongNames reads it.
import assert from "node:assert/strict";
import { test } from "node:test";
import { anotherAlbumTake, withoutEditionTag, withoutFeaturing } from "../src/names.ts";

test("a guest marker stops at a word boundary in every script", () => {
  for (const title of ["Song (ftの Artist)", "Song (ＦＴの Artist)", "Song 【featё Artist】", "Song （featuring한 Artist）"]) {
    assert.equal(withoutFeaturing(title), title);
    assert.equal(withoutEditionTag(title), title);
  }
  // A name in wide brackets can belong to the preceding guest.
  assert.equal(withoutFeaturing("Song ft. A （ftの Artist）"), "Song");
  assert.equal(withoutEditionTag("Song ft. A （ftの Artist）"), "Song （ftの Artist）");
});

test("the M/V label can sit between the guest and the edition", () => {
  for (const title of ["Song M/V", "Song (M/V)", "Song【m/v】", "Song〔 M/V 〕", "Song［M/V］", "Song（M/V）",
    "Song (feat. A) M/V (Remastered)", "Song M/V [M/V]", "Song (feat. A (M/V)) - Remastered"]) {
    assert.equal(withoutEditionTag(title), "Song", title);
  }
  for (const title of ["M/V", "(M/V)", "Song M/Video", "Song M/V曲", "SongM/V", "Song「M/V」"]) {
    assert.equal(withoutEditionTag(title), title);
  }
  assert.equal(withoutEditionTag("Song M/V (Live)"), "Song (Live)");
});

test("an edition word inside a longer name stays in the title", () => {
  for (const tag of ["Remasteredれ", "ΩRemaster", "한Mono", "Stereo\u0301", "映像OST", "Theme Song集"]) {
    const title = "Song (" + tag + ")";
    assert.equal(withoutEditionTag(title), title);
  }
  for (const tag of ["Remastered 2011", "Ω Mono", "☃\u0301Stereo", "映像 OST", "Theme Song"]) {
    assert.equal(withoutEditionTag("Song (" + tag + ")"), "Song", tag);
  }
});

test("a guest marker cannot end a word just before a formatting character", () => {
  for (const title of ["Song (ft\u00ad Artist)", "Song (feat\u0601 Artist)", "Song【ＦＴ\u200b Artist】"]) {
    assert.equal(withoutFeaturing(title), title);
    assert.equal(withoutEditionTag(title), title);
  }
});

test("a styled digit after a guest marker belongs to the same word", () => {
  assert.equal(withoutFeaturing("Song ft. A （featuring𝟐 Artist）"), "Song");
  assert.equal(withoutFeaturing("Song (ft² Artist)"), "Song (ft² Artist)");
  assert.equal(withoutEditionTag("Song (ＦＴ² Artist)"), "Song (ＦＴ² Artist)");
  // The final edition pass reads the original spelling, where ² is no decimal digit.
  assert.equal(withoutEditionTag("Song (ft² Artist)"), "Song");
  assert.equal(withoutFeaturing("Love𝟐 ft. A (feat. B)"), "Love𝟐 ft. A");
});

test("a word ending in ft beside another script leaves the order of cuts alone", () => {
  for (const name of ["Giftを", "Swiftな", "Song 𝐟𝐞𝐚𝐭な"]) {
    assert.equal(withoutEditionTag(name + " (feat. A (feat. B) - Remastered)"), name + " (feat. A");
  }
});

test("the small full stop and the one dot leader mark a guest like the wide full stop", () => {
  for (const dot of ["﹒", "․", "．"]) {
    assert.equal(withoutFeaturing("Song ft" + dot + " A"), "Song");
    assert.equal(withoutEditionTag("Song (ft" + dot + " Artist)"), "Song");
  }
  assert.equal(withoutFeaturing("Song ft。 A"), "Song ft。 A");
});

test("a wide bracket of a guest's name leaves a take after it in its own bracket", () => {
  // The name's bracket never closes, so it can't stand for the take's either.
  assert.equal(withoutFeaturing("Song ft. X（Y ［Remix］"), "Song ［Remix］");
  assert.equal(withoutFeaturing("Song ft. X（Y （Remix）"), "Song （Remix）");
});

test("a guest's bracket that closes leaves the next take outside every bracket", () => {
  assert.equal(withoutFeaturing("Song (feat. A) ft. B （Remix）"), "Song （Remix）");
  assert.equal(withoutFeaturing("Song （feat. A） ft. B （Remix）"), "Song （Remix）");
  assert.equal(withoutFeaturing("Song ［feat. A］ ft. B ［Remix］"), "Song ［Remix］");
  // Within the guest's bracket, a take is part of the guest's name.
  assert.equal(withoutFeaturing("Song （feat. A （Remix））"), "Song");
  assert.equal(withoutFeaturing("Song ［feat. A ［Remix］］"), "Song");
});

test("a wide bracket opens a guest only with the marker first", () => {
  assert.equal(withoutFeaturing("Song ft. X（Left）"), "Song");
  assert.equal(withoutFeaturing("Song ft. X（Left Remix）"), "Song（Left Remix）");
});

test("a take in a wide bracket after a guest counts in any of its parts", () => {
  assert.equal(withoutFeaturing("Song ft. X（Remix - Foo）"), "Song（Remix - Foo）");
  assert.equal(withoutFeaturing("Song ft. X（Foo - Remix）"), "Song（Foo - Remix）");
});

test("a guest's dash followed by another dash still reads the edition before a bracket", () => {
  for (const spaces of [" ", "  "]) {
    assert.equal(withoutFeaturing(`Song ft. X -${spaces}- Remastered (Live)`), "Song (Live)");
    assert.equal(withoutEditionTag(`Song ft. X -${spaces}- Remastered (Live)`), "Song (Live)");
  }
  // A second dash after the edition starts another tag, so the guest ends at the first.
  for (const dash of ["-", "–", "—", "－"]) {
    for (const next of ["Live", "Foo"]) {
      assert.equal(withoutFeaturing(`Song ft. X - Remastered ${dash} ${next} (Video)`), `Song - Remastered ${dash} ${next} (Video)`);
    }
  }
});

test("an em dash right inside the bracket that opens a tag is part of the tag", () => {
  for (const tag of ["(—Remastered)", "（—Remastered）", "[—Remastered]", "［—Mono］", "【—Mono】", "〔—Mono〕", "(— Remastered)", "( —Remastered)", "(—Mono"]) {
    assert.equal(withoutEditionTag(`Song ${tag}`), "Song", tag);
  }
  assert.equal(withoutEditionTag("Rock － Original（—Mono featuring A B"), "Rock － Original");
  // It names the edition after a guest's name too, so it isn't part of that name.
  assert.equal(withoutFeaturing("Song ft. X（—Remastered）"), "Song（—Remastered）");
  assert.equal(withoutFeaturing("Song ft. X（— Remastered）"), "Song（— Remastered）");
  assert.equal(withoutFeaturing("Song ft. X（—Live）"), "Song（—Live）");
  // A second em dash still starts another tag, and one after a letter sets a part apart.
  assert.equal(withoutEditionTag("Song (——Remastered)"), "Song (");
  assert.equal(withoutEditionTag("Song (A—Remastered)"), "Song (A");
});

test("a guest marked in wide or styled letters goes before any tag, and only then", () => {
  // A tag cut later can't free it: what's left is read as written.
  assert.equal(withoutEditionTag("Song ｆｔ． A —Remastered）"), "Song ｆｔ． A");
  assert.equal(withoutEditionTag("Song ft． A —Remastered）"), "Song ft． A");
  assert.equal(withoutEditionTag("Song Ｆｔ. A —Remastered）"), "Song Ｆｔ. A");
  assert.equal(withoutEditionTag("Song feaｔ A —Remastered）"), "Song feaｔ A");
  assert.equal(withoutEditionTag("Song ｆeat. A —Remastered）"), "Song ｆeat. A");
  assert.equal(withoutEditionTag("Song featｕｒｉｎｇ A —Remastered）"), "Song featｕｒｉｎｇ A");
  assert.equal(withoutEditionTag("𝐒𝐨𝐧𝐠 ｆｔ． A —Remastered）"), "𝐒𝐨𝐧𝐠 ｆｔ． A");
  assert.equal(withoutEditionTag("Song ｆｔ． A ft. B —Remastered）"), "Song ｆｔ． A");
  assert.equal(withoutEditionTag("Song ｆｔ． A —Remastered） ｆｔ． B"), "Song ｆｔ． A");
  assert.equal(withoutEditionTag("Song 𝐟𝐭. A —Mono】 ft. B"), "Song 𝐟𝐭. A");
  assert.equal(withoutEditionTag("后来 ｆｔ． Love —Original） ｆｔ． Love"), "后来 ｆｔ． Love");
  assert.equal(withoutEditionTag("Live 𝐟𝐞𝐚𝐭. 后来 —Original】 [Original]"), "Live 𝐟𝐞𝐚𝐭. 后来");
  // Written as read, a guest freed by a cut tag goes on the next pass.
  assert.equal(withoutEditionTag("Song ft. A —Remastered） ft. B"), "Song");
  assert.equal(withoutEditionTag("Song FT. A —Remastered）"), "Song");
  assert.equal(withoutEditionTag("𝐒𝐨𝐧𝐠 ft. A —Remastered）"), "𝐒𝐨𝐧𝐠");
  assert.equal(withoutEditionTag("Song ft. 后来 —Remastered）"), "Song");
  assert.equal(withoutEditionTag("ＬＥＦＴ ft. A —Remastered）"), "ＬＥＦＴ");
  assert.equal(withoutEditionTag("Song ft. A —Remastered） ｆｔ． B"), "Song");
  assert.equal(withoutEditionTag("Song ｆｔ． A (Remastered) ft. B"), "Song");
  assert.equal(withoutEditionTag("Song (2011 Remaster) ｆｔ． A"), "Song");
  // A marker in plain letters is wide by its full stop alone, "Song ft． A", and goes before any tag as well.
  assert.equal(withoutEditionTag("Song ft． A"), "Song");
  assert.equal(withoutEditionTag("Song ft． - Remastered 2011", false), "Song");
  assert.equal(withoutEditionTag("Song (ｆｅａｔ． A) ft. B —Remastered）"), "Song");
  assert.equal(withoutEditionTag("Song ｆｅａｔｕｒｉｎｇ A (Remastered) ft. B"), "Song");
  assert.equal(withoutEditionTag("Song　ｆｔ．A —Remastered）"), "Song　ｆｔ．A");
  // One inside another goes too, the inner one first, and all before the edition that a cut of the inner one shows.
  assert.equal(withoutEditionTag("Song (ｆｔ． A (ｆｔ． B))"), "Song");
  assert.equal(withoutEditionTag("Song (ｆｅａｔ． A (feat. B) - Remastered)"), "Song");
  // Written plainly, the edition goes first and takes the outer guest's bracket, as the app reads it.
  assert.equal(withoutEditionTag("Song (feat. A (feat. B) - Remastered)"), "Song (feat. A");
  assert.equal(withoutEditionTag("ＬＥＦＴＹ (feat. A (feat. B) - Remastered)"), "ＬＥＦＴＹ (feat. A");
  assert.equal(withoutEditionTag("ＬＥＦＴＹ (feat A (feat B) - Remastered)"), "ＬＥＦＴＹ (feat A");
  // A video's title keeps no subtitle after a guest, whichever way the guest is marked.
  assert.equal(withoutEditionTag("Song ｆｔ． A - Part 1"), "Song - Part 1");
  assert.equal(withoutEditionTag("Song ｆｔ． A - Part 1", false), "Song");
  assert.equal(withoutEditionTag("Song ft. A - Part 1", false), "Song");
  // A title of only guests and spaces stays whole.
  assert.equal(withoutEditionTag("（ｆｅａｔ． Guest） "), "（ｆｅａｔ． Guest） ");
  // A marker that starts the title marks no guest.
  assert.equal(withoutEditionTag("ｆｔ． A —Remastered）"), "ｆｔ． A");
});

test("a take mark before \"by\" names the take, not what the credit after it says", () => {
  // As the app's lastTakeOf reads it, only the words before "by" can name the take.
  assert.equal(anotherAlbumTake("Album", "Song (カバー by Remix)", undefined, "Song (カバー)"), false);
  assert.equal(anotherAlbumTake("Album", "Song (カバー by Remix)", undefined, "Song (Remix)"), true);
});
