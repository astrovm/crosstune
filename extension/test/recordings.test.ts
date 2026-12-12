import assert from "node:assert/strict";
import { test } from "node:test";
import { Apis } from "../src/apis.ts";
import { lookFor } from "../src/matcher.ts";
import { withoutEditionTag } from "../src/names.ts";
import { internet } from "./support.ts";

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
