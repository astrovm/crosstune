import assert from "node:assert/strict";
import { test } from "node:test";
import { Apis } from "../src/apis.ts";
import { lookFor } from "../src/matcher.ts";
import { anotherAlbumTake, withoutEditionTag, withoutFeaturing } from "../src/names.ts";
import { internet } from "./support.ts";

test("only the guest disappears, even beside a styled letter", () => {
  assert.equal(withoutFeaturing("𝐒𝐨𝐧𝐠 (𝐟𝐞𝐚𝐭. Guest)"), "𝐒𝐨𝐧𝐠");
  assert.equal(withoutFeaturing("Song (ft. Guest)"), "Song");
});

test("wide and styled guest markers leave the rest of the title as written", () => {
  for (const guest of ["（ｆｅａｔ． Guest）", "(𝐟𝐞𝐚𝐭. Guest)", "［ＦＴ． Guest］", "𝐟𝐞𝐚𝐭. Guest"]) {
    assert.equal(withoutEditionTag(`Ｓｏｎｇ ${guest} (2019 Remaster)`), "Ｓｏｎｇ");
    assert.equal(withoutEditionTag(`Song (Live) ${guest}`), "Song (Live)");
  }
  assert.equal(withoutEditionTag("ﬂow (𝐟𝐞𝐚𝐭. A)"), "ﬂow");
  assert.equal(withoutEditionTag("𝐒𝐨𝐧𝐠 (𝐟𝐞𝐚𝐭. A) [feat. B] (Live)"), "𝐒𝐨𝐧𝐠 (Live)");
  for (const title of ["6 ｆｔ． Under", "Song （ｆｅａｔｈｅｒ）", "（ｆｅａｔ． Guest）", "Song （ｆｅａｔ． Guest）́"]) {
    assert.equal(withoutEditionTag(title), title);
  }
});

test("the end of a guest stays separate from the next title or recording note", () => {
  assert.equal(withoutFeaturing("Song( feat. A)𝐁"), "Song𝐁");
  assert.equal(withoutFeaturing("Song  featuring   Guest   (Live)"), "Song   (Live)");
  assert.equal(withoutFeaturing("Song ft Guest(Live)"), "Song(Live)");
  assert.equal(withoutFeaturing("Song (featuring Guest)"), "Song");
  assert.equal(withoutFeaturing("6  ft Under"), "6  ft Under");
});

test("a live note can name another recording and several notes must all agree", () => {
  for (const tag of ["Live  Remix Version", "En Vivo Acoustic", "Ao Vivo Cover", "En Directo Karaoke", "ライブ リミックス", "라이브 리믹스", "現場 混音", "现场 伴奏"]) {
    assert.equal(anotherAlbumTake(`Hits (  ${tag} )`, "Song"), true, tag);
  }
  assert.equal(anotherAlbumTake("Hits (Acoustic) (Cover)", "Song (Cover)"), true);
  assert.equal(anotherAlbumTake("Hits (Acoustic) (Cover)", "Song (Cover) (Acústico)"), false);
  assert.equal(anotherAlbumTake("Hits - Mono - Instrumental", "Song"), true);
  assert.equal(anotherAlbumTake("Hits - Live  Karaoke (Mono)", "Song"), true);
  assert.equal(anotherAlbumTake("Hits (ReLive Mix)", "Song"), false);
  assert.equal(anotherAlbumTake("Hits (Alive Instrumental)", "Song"), false);
  assert.equal(anotherAlbumTake("Hits (Live Forever)", "Song"), false);
  assert.equal(anotherAlbumTake("Hits (2018 Remaster)", "Song"), false);
});

function row(album: string, videoId: string) {
  const flexColumns = ["Live Forever", `AC/DC • ${album} • 1:30`].map((text) => ({
    musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text }] } },
  }));
  return { musicResponsiveListItemRenderer: { flexColumns, playlistItemData: { videoId } } };
}

async function opens(title: string, ...rows: ReturnType<typeof row>[]) {
  const page = { contents: { sectionListRenderer: { contents: [{ musicShelfRenderer: { contents: rows } }] } } };
  const net = internet([["https://music.youtube.com/youtubei/v1/search", JSON.stringify(page)]]);
  return lookFor("youtubemusic", { title, type: "track", artist: "AC/DC", lengthMs: 90_000 }, new Apis(net.fetch, "US"));
}

test("a tagged album identifies another recording even when the row has a plain title", async () => {
  const studio = row("Hits (2019 Remaster)", "studio00000");
  for (const tag of ["(MTV Unplugged) (Instrumental)", "[Remix]", "(Acoustic)", "(Karaoke Version)", "（伴奏）", "【リミックス】", "- 커버"]) {
    const other = row(`Hits ${tag}`, "another0000");
    for (const rows of [[other, studio], [studio, other]]) {
      assert.deepEqual(await opens("Live Forever", ...rows), { kind: "found", url: "https://music.youtube.com/watch?v=studio00000" });
    }
    assert.deepEqual(await opens("Live Forever", other), { kind: "missing" });
  }
  assert.deepEqual(await opens("Live Forever (Remix)", studio, row("Hits (Remix)", "another0000")), {
    kind: "found", url: "https://music.youtube.com/watch?v=another0000",
  });
});
