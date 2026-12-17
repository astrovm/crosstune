import assert from "node:assert/strict";
import { test } from "node:test";
import { Apis } from "../src/apis.ts";
import { decide } from "../src/destination.ts";
import { linkFor } from "../src/links.ts";
import { resolveMetadata } from "../src/resolver.ts";
import { lookFor } from "../src/matcher.ts";
import { anotherAlbumTake, bareTitle, sameRecording, withoutEditionTag, withoutFeaturing } from "../src/names.ts";
import { internet, spotifyAlbumEmbed, spotifyEmbed, type Answered } from "./support.ts";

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
  assert.equal(anotherAlbumTake("Hits (Alive Acoustic)", "Song"), false);
  assert.equal(anotherAlbumTake("Hits (Original Instrumental)", "Song"), true);
  assert.equal(anotherAlbumTake("Hits (Live Forever)", "Song"), false);
  assert.equal(anotherAlbumTake("Hits (2018 Remaster)", "Song"), false);
});

test("live arrangements on live albums match while studio links still reject tagged albums", () => {
  for (const [title, album] of [
    ["Song (Live Acoustic)", "MTV Unplugged"],
    ["Song (Live Acoustic)", "Hits (Live)"],
    ["Song (Live Remix)", "Hits (Live)"],
    ["Song (Live) (Acoustic)", "Hits (Live)"],
    ["Song (Live 2023)", "Hits (Live)"],
    ["Song (Live Sessions)", "Hits (Live)"],
    ["Song (Live Concert)", "Hits (Live)"],
    ["Song (Live Performance)", "Hits (Live)"],
    ["Song (ライブバージョン)", "ライブ"],
    ["Song (2019 Live)", "Hits (Live)"],
    ["Song (Live - 1991)", "Hits (Live)"],
    ["Song Remix", "Hits (Remix)"],
    ["Song (2020 Acoustic)", "Hits (Acoustic)"],
    ["Song (Piano Karaoke Version)", "Hits (Karaoke)"],
    ["Song (Acoustic Cover by Artist)", "Hits (Cover)"],
  ] as const) {
    assert.equal(sameRecording(title, title, album), true, `${title} / ${album}`);
  }
  for (const album of [
    "Hits (Live 2023)",
    "Hits (ライブバージョン)",
    "Hits (Live Sessions)",
    "Hits (Piano Karaoke Version)",
  ]) {
    assert.equal(sameRecording("Song", "Song", album), false, album);
  }
  assert.equal(sameRecording("Song (Live)", "Song (Live Acoustic)", "Hits (Live)"), false);
  assert.equal(sameRecording("Song (Live Acoustic)", "Song", "Hits (Live)"), false);
  assert.equal(sameRecording("Song (Acoustic Cover by Artist)", "Song (Acoustic Cover by Artist)", "Hits (Acoustic)"), false);
  assert.equal(sameRecording("Song (Piano Karaoke Version)", "Song (Piano Karaoke Version)", "Hits (Piano)"), false);
});

test("competing takes inside an unplugged show tag reject a plain live recording", () => {
  for (const album of [
    "Hits (Unplugged in Tokyo Remix)",
    "Hits (Unplugged in Tokyo Karaoke)",
    "Hits (Unplugged Live Remix)",
    "Hits (Unplugged Live Cover)",
    "Hits (MTV Unplugged Live Remix)",
    "Hits (MTV Unplugged in New York Remix)",
    "Hits (MTV Unplugged at Studio Karaoke)",
    "Hits (MTV Unplugged (Karaoke))",
    "Hits (🎸 MTV Unplugged(Remix))",
  ]) {
    assert.equal(sameRecording("Song (Live)", "Song (Live)", album), false, album);
  }
  assert.equal(anotherAlbumTake("Hits (MTV Unplugged カラオケ)", "Song"), false);
  assert.equal(sameRecording("Song (Live)", "Song", "Hits (MTV Unplugged カラオケ)"), false);
  assert.equal(sameRecording("Song (Live)", "Song", "Hits (MTV Unplugged ライブ)"), true);
  for (const album of [
    "Hits (MTV Unplugged Live)",
    "Hits (MTV Unplugged in New York)",
    "Hits (Unplugged at the Mix Lounge)",
    "Hits (MTV Unplugged (Deluxe))",
    "Hits (MTV Unplugged ライブ)",
    "Hits (MTV Unplugged 라이브)",
    "Hits (MTV Unplugged in Concert)",
    "Hits (MTV Unplugged Live Session)",
    "Hits (MTV Unplugged Live Sessions)",
    "Hits (MTV Unplugged Live Tour)",
    "Hits (MTV Unplugged Live Ver)",
    "Hits (MTV Unplugged Live En Vivo)",
    "Hits (MTV Unplugged Live En Directo)",
  ]) {
    assert.equal(sameRecording("Song (Live)", "Song (Live)", album), true, album);
  }
});

test("candidate tags are not re-scanned loosely for unplugged or incidental venue words", () => {
  assert.equal(sameRecording("Song", "Song (Unplugged)", "MTV Unplugged", "MTV Unplugged"), true);
  assert.equal(sameRecording("Song", "Song (MTV Unplugged)", "MTV Unplugged", "MTV Unplugged"), true);
  assert.equal(sameRecording("Song", "Song (Unplugged)", "Hits", "Hits (Unplugged)"), true);
  assert.equal(sameRecording("Song", "Song (アンプラグド)", "Hits (アンプラグド)", "Hits (アンプラグド)"), true);
  assert.equal(sameRecording("Song (Live)", "Song (Unplugged)", "Hits (Unplugged)"), true);
  assert.equal(sameRecording("Song (Live)", "Song (Live at Piano Bar)", "Hits (Live)"), true);
  assert.equal(anotherAlbumTake("Hits (Live)", "Song", "Hits (Live)", "Song (Live at Piano Bar)"), false);
  assert.equal(sameRecording("Song", "Song (Short Version)", "Hits"), true);
  assert.equal(sameRecording("Song", "Song (アンプラグド)", "Hits", "Hits"), false);
  assert.equal(sameRecording("Song", "Song (ボーナストラック)", "Hits", "Hits"), false);
  assert.equal(sameRecording("Song (!!!)", "Song (Special)", "Hits"), false);
});

test("unplugged show tags locate nested brackets across surrogate pairs", () => {
  assert.equal(anotherAlbumTake("Hits (🎸 MTV Unplugged(Deluxe))", "Song"), true);
  assert.equal(anotherAlbumTake("Hits (🎸🎸 MTV Unplugged (Deluxe))", "Song"), true);
  assert.equal(anotherAlbumTake("Hits (🎸 MTV Unplugged (Deluxe) (2020))", "Song"), true);
  assert.equal(anotherAlbumTake("Hits ((MTV Unplugged))", "Song"), false);
});

function row(album: string, videoId: string, title = "Live Forever") {
  const flexColumns = [title, album === "" ? "AC/DC" : `AC/DC • ${album} • 1:30`].map((text) => ({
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

test("only a final tag comes off the title, however much space separates it", () => {
  assert.equal(bareTitle("Echo (Live) Tonight"), "Echo (Live) Tonight");
  assert.equal(bareTitle("Echo(Live)"), "Echo");
  assert.equal(bareTitle("Echo   (Live)   —   Session"), "Echo");
  assert.equal(bareTitle("Echo–Session"), "Echo–Session");
});

test("a guest before a spaced dash leaves the recording label and its spelling intact", () => {
  for (const suffix of [" - Live", " - Remix", "  – Ｌｉｖｅ", "　－　Ｒｅｍｉｘ", " — Live (2019 Remaster)", " - Part 1", "  —  Finale"]) {
    for (const guest of ["feat. A", "ｆｔ． A-B", "𝐟𝐞𝐚𝐭. 𝐀"]) {
      assert.equal(withoutFeaturing(`𝐒ｏｎｇ ${guest}${suffix}`), `𝐒ｏｎｇ${suffix}`);
    }
  }
  assert.equal(withoutEditionTag("Song feat. A - Remix"), "Song - Remix");
  assert.equal(withoutEditionTag("Song feat. A - Live"), "Song - Live");
  assert.equal(withoutEditionTag("Song feat. A - Part 1 - 2019 Remaster"), "Song - Part 1");
  assert.equal(withoutFeaturing("Song ft. X - Remastered"), "Song - Remastered");
  assert.equal(withoutEditionTag("Song ft. X - Remastered (Live)"), "Song (Live)");
  assert.equal(withoutEditionTag("Song ft. X — Remastered (Live)"), "Song (Live)");
  assert.equal(withoutEditionTag("Song ft. X - Part 1 (Live)"), "Song - Part 1 (Live)");
  assert.equal(withoutFeaturing("Song ft. X - Live Remaster (Mono)"), "Song - Live Remaster (Mono)");
  assert.equal(withoutFeaturing("Song ft. X - Part 1 - Remaster (Live)"), "Song - Part 1 - Remaster (Live)");
  assert.equal(withoutFeaturing("Song ft. A -B"), "Song");
  assert.equal(withoutFeaturing("Song ft. A- B"), "Song");
});

test("a take or an edition in wide brackets ends a guest written out, and another name goes with the guest, as in the app", () => {
  const read = {
    "Song ft. X（Remix）": "Song（Remix）", "Song feat. X （Live）": "Song （Live）", "Song ft. X［Remix］": "Song［Remix］",
    "Song ft. X（ライブ）": "Song（ライブ）", "Song ft. X（Remastered 2011）": "Song（Remastered 2011）",
    "Song ｆｔ． X（Remix）": "Song（Remix）", "Song 𝐟𝐞𝐚𝐭. X（Live）": "Song（Live）",
    "Song ft. X（Remix） - Remastered 2011": "Song（Remix） - Remastered 2011", "Song ft. X - Remastered（Live）": "Song（Live）",
    "Song ft. 나비（NAVi）（Remix）": "Song（Remix）", "Song) ft. X（Remix）": "Song)（Remix）",
    "Fake Song feat. 나비（NAVi）": "Fake Song", "Song ｆｔ． 나비（NAVi）": "Song", "Song ft. X［Alias］": "Song",
    "Song ft. X（Live Forever）": "Song",
    // Only a bracket of its own kind closes it, with no other between, and only a wide one of those shapes.
    "Song ft. X（Remix": "Song", "Song ft. X［Remix）": "Song", "Song ft. X（Re(mix）": "Song(mix）",
    "Song ft. X﹙Remix﹚": "Song", "Song ft. X（Remastered—2011）": "Song",
    // Inside a bracket, a wide one is the guest's, whatever it holds.
    "Song【feat. 나비（NAVi）】": "Song", "Song（feat. 나비（NAVi））": "Song", "Song (feat. X（Remix）)": "Song",
    "Song ft. A (Live ft. B（Remix）)": "Song (Live ft. B（Remix）)",
    // A wide bracket that closes none is the guest's too.
    "Song ft. X）": "Song", "Song (feat. X）": "Song (feat. X）",
    // Spaces after a wide bracket are read past for a guest marker, up to the end of the name.
    "Song （ feat. Guest） Live": "Song Live", "Song ft. A（  feat. B） Live": "Song Live", "Song ft. X（ Remix）": "Song（ Remix）",
    "Song（ Remix）": "Song（ Remix）", "Song（ ": "Song（ ", "Song ft. X（ ": "Song",
    // A small bracket is a bracket. The single character ⑴ stays a number when finding where the guest ends.
    "Song ft. X（Live ﹙2011﹚）": "Song", "Song ft. X（Live ⑴）": "Song（Live ⑴）",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(read).map((title) => [title, withoutFeaturing(title)])), read);
  // The edition cut reads a wide bracket as the ASCII one, as before: there a guest ends at any.
  assert.equal(withoutEditionTag("Song ft. X（Remix）"), "Song（Remix）");
  assert.equal(withoutEditionTag("Fake Song feat. 나비（NAVi）"), "Fake Song（NAVi）");
  assert.equal(withoutEditionTag("Song ft. X（Remastered 2011）"), "Song");
});

test("a guest's dash and what follows it read as in the app", () => {
  const read = {
    // Any dash after a guest reads as a hyphen for the edition before a bracket, and a second one starts another tag.
    "Song ft. X － Album Version (Live)": "Song (Live)", "Love ft. 后来 － Album Version【Instrumental】": "Love【Instrumental】",
    "Song ft. X - — Remastered (Live)": "Song (Live)",
    "Song ft. X — Remastered—2011 (Live)": "Song (Live)", "Song ft. X - Remastered — Live (Mono)": "Song - Remastered — Live (Mono)",
    "Song ft. X - Remastered － Live (Mono)": "Song - Remastered － Live (Mono)",
    // What's left at the dash is read for guests again.
    "Song ft. A - Hate ［Official Video］ ft. B": "Song - Hate ［Official Video］", "X ｆｔ． 나비 – Hate ［Official Video］ ft. A B": "X – Hate ［Official Video］",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(read).map((title) => [title, withoutFeaturing(title)])), read);
  // An em dash right after the spaces that start a tag is a letter of it; within the tag, it ends it however it's spaced.
  const editions = {
    "Song ( — 2011 Remaster)": "Song", "나비 ft. Song（ — 2011 Remaster": "나비",
    "Song (Remastered — 2011)": "Song (Remastered — 2011)", "Song (Remastered —2011)": "Song (Remastered —2011)",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(editions).map((title) => [title, withoutEditionTag(title)])), editions);
});

test("an em dash sets a tag apart however it's spaced only where a note of the recording or an edition follows it, as in the app", () => {
  const read = {
    "Love—Hate": "Love—Hate", "Rock—Paper—Scissors": "Rock—Paper—Scissors", "Live—Evil": "Live—Evil", "Love —Hate": "Love —Hate",
    "Love— Hate": "Love— Hate", "Love—Hate (Live)": "Love—Hate", "Love—Hate—Live": "Love—Hate",
    "Song—Live": "Song", "Song —Live": "Song", "Song— Live": "Song", "Song—Remastered 2011—Live": "Song",
    "Song—Live (Remix)": "Song", "Song—Live at Wembley": "Song", "Song—Album Version": "Song", "Song—主題歌": "Song",
    "Song (Live)—Remastered 2011": "Song",
    // An em dash that joins words is a letter of the name, so the tag before it is read, and a trailing one hides none.
    "Song - Live—": "Song", "Song - Love—Hate": "Song",
    // A note of marks and the words that go with them, as the app reads it, "Part 2" or "Official Video", but not every take.
    "Song—Part 2": "Song", "Song—Extended Mix": "Song", "Song—Official Video": "Song", "Song—Radio Edit": "Song", "Song—ライブ": "Song",
    "Song—Off Vocal": "Song—Off Vocal", "Song—TV Size": "Song—TV Size", "A B feat. Hate——Part 2": "A B feat. Hate",
    "Song—Club Mix": "Song", "Song—originally by Q": "Song", "Song—Taylor's Version": "Song", "Song—Hate Mix": "Song—Hate Mix",
    // Chinese writes a dash as two em dashes: the tag starts at the first.
    "后来——Live": "后来", "Song——Live": "Song", "Song —— Live": "Song", "Song——Remastered 2011": "Song",
    // A title that's only a tag, or a dash of its own, stays whole.
    "—Intro": "—Intro", "——Live": "——Live", "—Remastered 2011": "—Remastered 2011", "Song—": "Song—", "Song —": "Song —",
    "Rock–Paper": "Rock–Paper", "1984–85": "1984–85", "Song –Live": "Song –Live", "Song– Live": "Song– Live", "": "",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(read).map((title) => [title, bareTitle(title)])), read);
  const editions = ["Song—Remastered 2011", "Song —Remastered", "Song— Mono", "Song—Original", "Song——Remastered 2011", "Song—2011 Remaster"];
  assert.deepEqual(editions.map((title) => withoutEditionTag(title)), editions.map(() => "Song"));
  // With spaces before a run of them, the spaces go with the tag, and what's before it is read for another.
  const spaced = {
    "Song —— Remastered 2011": "Song", "Live —— Album Version": "Live",
    "Hate ~ Remastered 2011 [Radio Edit] —— Original": "Hate ~ Remastered 2011", "X —— Radio Edit — Live —— Original": "X —— Radio Edit — Live",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(spaced).map((title) => [title, withoutEditionTag(title)])), spaced);
  for (const title of ["Song—Live", "Song—Remastered—Live", "—Remastered 2011", "Love—Hate", "Song (Remastered—2011)"]) {
    assert.equal(withoutEditionTag(title), title);
  }
});

test("after an em dash, a year or the word a mark goes with can lead a note, and marks can be written with digits, as in the app", () => {
  const notes = [
    "Song—2019 Live", "Song—2019 Live at Wembley", "Song—en vivo", "Song—ao vivo", "Song—en vivo at Wembley", "Song—a cappella",
    "Song—a capella", "Song—re recorded", "Song—music video",
    "Song—Live2019", "Song—live2", "Song—4klive", "Song—カバーlive",
    // What an em dash sets apart is read up to the next dash or bracket that opens.
    "Song—Live (Hate)", "Song—Live—Hate",
  ];
  assert.deepEqual(notes.map(bareTitle), notes.map(() => "Song"));
  const words = [
    // Only a year of four digits leads, only before a mark, and with only known words after it, or a place.
    "Song—201 Live", "Song—20190 Live", "Song—2019 Love", "Song—2019 Edit", "Song—2019 Live Wembley", "Song—en vivo Wembley",
    // Each lead word goes with its own mark only.
    "Song—en cappella", "Song—ao recorded", "Song—a vivo", "Song—re video", "Song—music recorded", "Song—en",
    // A mark starts the word, and digits join only after one.
    "Song—Love2019", "Song—2live", "Song—livex",
    // Only the first word owns a version, after an apostrophe.
    "Song—Taylors Version", "Song—Taylor s Version", "Song—'s Version", "Song—Taylor Swift's Version",
  ];
  assert.deepEqual(words.map(bareTitle), words);
});

test("after an em dash, a quoted place it's from, a caption or a language's version is a note, as in the app", () => {
  const notes = {
    'Song—From "Movie"': "Song", "Song—From 'Movie'": "Song", "Song—Letra": "Song", "Song—Video Oficial": "Song",
    "Song—Letra Oficial": "Song", "曲—公式": "曲", "Song—Videoclip": "Song", "Song—VideoOficial": "Song",
    "Song—Spanish Version": "Song", "Song—English Ver": "Song", "Song—Japanese Version 2": "Song", "Song—Español Version": "Song",
    "Song—Spanish Radio Version": "Song", "Song—SpanishVersion": "Song", "Song—Spanishversion2": "Song", "Song—SpanishVersion12": "Song", "Song—Spanish Version2": "Song",
    "Song—FrenchVersion": "Song", "Song—English Version𝟐": "Song", "Song—Live𝟐𝟎𝟏𝟗": "Song",
  };
  assert.deepEqual(Object.fromEntries(Object.keys(notes).map((title) => [title, bareTitle(title)])), notes);
  const words = [
    // A place it's from is quoted, and a caption is one of its own words.
    "Song—From Movie", "Song—Movie 'From'", "Song—Officially", "Song—Letras",
    // A language's version starts with the language and ends with the version, with only known words or languages between.
    "Song—Hate Version", "Song—Version Spanish", "Song—Spanish Hate Version", "Song—Spanish", "Song—Spanish Radio", "Song—Hateversion", "Song—Englishver", "Song—English 2Version",
    "Song—Radio Spanish Version", "Song—EnglishClassic", "Song—Undefined Version",
  ];
  assert.deepEqual(words.map(bareTitle), words);
});

test("a full-width hyphen sets no tag apart, as in the app, though it still ends a guest", () => {
  for (const title of ["Song － Remastered 2011", "Song － Live", "Song (Live) － Remastered 2011", "Song － Part 2"]) {
    assert.equal(withoutEditionTag(title), title);
    assert.equal(bareTitle(title), title);
  }
  assert.equal(withoutFeaturing("Song feat. A － Live"), "Song － Live");
});

test("a subtitle after a guest distinguishes two parts of the same song", async () => {
  const title = "Song feat. Rae - Part 1";
  const other = row("Hits", "wrong000000", "Song feat. Rae - Part 2");
  assert.deepEqual(await opens(title, row("Hits 1", "wrong000000", "Song feat. Rae - Part 2")), { kind: "missing" });
  assert.equal(sameRecording("Song (Pt. 1)", "Song", "Hits Pt. 1"), false);
  assert.equal(sameRecording(title, "Song (Part 2)", "Song (Part 1)"), false);
  assert.equal(sameRecording(title, "Song", "Song (Part 1)"), true);
  assert.equal(sameRecording("Song (Pt. 1)", "Song (Remastered)", "Song - Pt. 1"), true);
  assert.equal(sameRecording(title, "Song - Part 2 (Remix 1)", "Hits"), false);
  assert.equal(sameRecording(title, "Song (Part 1) (Remastered)", "Hits"), true);
  assert.equal(sameRecording("Song (Pt. 1) (Live)", "Song - Pt. 1", "Hits (Live)"), true);
  for (const name of [title, "Song - Part 1", "Song (feat. Rae) - Part 1"]) {
    assert.deepEqual(await opens(title, other, row("Hits", "right000000", name)), {
      kind: "found", url: "https://music.youtube.com/watch?v=right000000",
    });
  }
  assert.deepEqual(await opens(title, other), { kind: "missing" });
});

test("a track's explicit flag never selects a different Deezer release", async () => {
  const link = "https://www.deezer.com/track/14408104";
  const song = { title: "Song", artist: { name: "Band" }, link, explicit_lyrics: true };
  const rows = [song, { ...song, link: "https://www.deezer.com/track/1234", explicit_lyrics: false }];
  const net = internet([["https://api.deezer.com/search/track", JSON.stringify({ data: rows })]]);
  const track = { type: "track", title: "Song", artist: "Band", explicit: false } as const;
  assert.deepEqual(await lookFor("deezer", track, new Apis(net.fetch, "US")), { kind: "found", url: link });
});

test("a version in East Asian brackets after the guest still names the recording", async () => {
  for (const tag of ["【Live】", "〔Live〕"]) {
    const title = `Song ft. Rae${tag} - Remaster`;
    const results = ["Song", "Song (Live)"].map((trackName, index) => ({
      trackName, artistName: "Alpha", trackViewUrl: `https://music.apple.com/album/song/${index + 1}`,
    }));
    const net = internet([["https://itunes.apple.com/search", JSON.stringify({ results })]]);
    assert.deepEqual(await lookFor("applemusic", { title, type: "track", artist: "Alpha" }, new Apis(net.fetch, "US")), {
      kind: "found", url: "https://music.apple.com/album/song/2",
    });
    assert.equal(withoutEditionTag(title), `Song${tag}`);
  }
  assert.equal(withoutEditionTag("Song ft. Rae【2019 Remaster】"), "Song");
  assert.equal(withoutEditionTag("Song【feat. Rae】〔Live〕"), "Song〔Live〕");
  assert.equal(withoutEditionTag("Song（ｆｔ． Rae）【Live】 — 2019 Remaster"), "Song【Live】");
  assert.equal(withoutEditionTag("Song〔Live; 2019 Remaster〕"), "Song〔Live; 2019 Remaster〕");
});

const spotify = "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT";
const apple = "https://music.apple.com/us/album/song/1?i=2";
const deezer = "https://www.deezer.com/track/14408104";
const track = { trackName: "Live Forever", artistName: "AC/DC", trackTimeMillis: 90_000 };
const instrumental = row("Hits (Instrumental)", "backing0000");
const vocal = row("Hits", "vocals00000");

function fromLink(url: string, source: Answered, rows: ReturnType<typeof row>[], target: "youtubemusic" | "youtube" = "youtubemusic") {
  const search = { contents: { sectionListRenderer: { contents: [{ musicShelfRenderer: { contents: rows } }] } } };
  const net = internet([
    ["https://open.spotify.com/embed/track/", spotifyEmbed("Live Forever", "AC/DC", 90_000)],
    [url === apple ? "https://itunes.apple.com/lookup" : url === deezer ? "https://api.deezer.com/track/" : spotify, source],
    ["https://music.youtube.com/youtubei/v1/search", JSON.stringify(search)],
  ]);
  return decide(url, target, { fetch: net.fetch, country: "US" });
}

test("a plain title on an instrumental album opens its own take in either order", async () => {
  const album = "Hits (Instrumental)";
  for (const [url, answer] of [
    [spotify, `<meta property="og:description" content="AC/DC · ${album} · Song · 2026"/>`],
    [apple, JSON.stringify({ results: [{ ...track, collectionName: album }] })],
    [deezer, JSON.stringify({ title: "Live Forever", artist: { name: "AC/DC" }, album: { title: album } })],
  ] as const) {
    for (const rows of [[vocal, instrumental], [instrumental, vocal], [instrumental]]) {
      assert.deepEqual(await fromLink(url, answer, rows), { kind: "go", how: "exact", url: "https://music.youtube.com/watch?v=backing0000" }, url);
    }
    assert.deepEqual(await fromLink(url, answer, [instrumental], "youtube"), { kind: "go", how: "exact", url: "https://www.youtube.com/watch?v=backing0000" });
    const onlyVocals = await fromLink(url, answer, [vocal]);
    assert.ok(onlyVocals.kind === "go" && onlyVocals.how === "search");
  }
});

test("when the track page gives no album, the embed still identifies the studio row", async () => {
  for (const source of ["unreachable", { status: 403 }, "<html></html>", '<meta property="og:description" content="AC/DC · Song · 2026"/>']) {
    assert.deepEqual(await fromLink(spotify, source, [instrumental, vocal]), { kind: "go", how: "exact", url: "https://music.youtube.com/watch?v=vocals00000" });
  }
});

test("Unplugged identifies a concert, including a link that requests it as Live", async () => {
  for (const album of ["Hits (Unplugged)", "Hits (アンプラグド)", "Hits (MTV Unplugged)", "MTV Unplugged in New York", "Hits (Unplugged in Tokyo)"]) {
    const concert = row(album, "concert0000");
    assert.deepEqual(await opens("Live Forever (Live)", vocal, concert), { kind: "found", url: "https://music.youtube.com/watch?v=concert0000" }, album);
    assert.deepEqual(await opens("Live Forever", concert, vocal), { kind: "found", url: "https://music.youtube.com/watch?v=vocals00000" }, album);
    assert.deepEqual(await fromLink(apple, JSON.stringify({ results: [{ ...track, collectionName: album }] }), [vocal, concert]),
      { kind: "go", how: "exact", url: "https://music.youtube.com/watch?v=concert0000" });
  }
  for (const tag of ["Unplugged Remix", "Unplugged Karaoke", "アンプラグドリミックス", "Unplugged Instrumental"]) {
    assert.deepEqual(await opens("Live Forever (Live)", row("Hits (" + tag + ")", "remix000000")), { kind: "missing" });
  }
  assert.deepEqual(await opens("Song (Live)", row("Live", "concert0000", "Song")), { kind: "found", url: "https://music.youtube.com/watch?v=concert0000" });
  assert.deepEqual(await opens("Live", row("Live", "studio00000", "Live")), { kind: "found", url: "https://music.youtube.com/watch?v=studio00000" });
  const unplugged = JSON.stringify({ results: [{ ...track, collectionName: "Hits (Unplugged)" }] });
  assert.deepEqual(await fromLink(apple, unplugged, [vocal, row("Hits", "concert0000", "Live Forever (Live)")]), {
    kind: "go", how: "exact", url: "https://music.youtube.com/watch?v=concert0000",
  });
});

test("a release label can move to the title but cannot identify another song", async () => {
  const tagged = { ...track, collectionName: "Hits (Instrumental)" };
  const onApple = JSON.stringify({ results: [tagged] });
  const named = row("Hits", "backing0000", "Live Forever (Instrumental)");
  const wrong = row("Hits", "another0000", "Other Song (Instrumental)");
  assert.deepEqual(await fromLink(apple, onApple, [wrong, named]), { kind: "go", how: "exact", url: "https://music.youtube.com/watch?v=backing0000" });
  assert.deepEqual(await opens("Song (Live)", row("Hits (Unplugged)", "concert0000", "Song")), {
    kind: "found", url: "https://music.youtube.com/watch?v=concert0000",
  });
  assert.deepEqual(await opens("Song (Live)", row("Hits (Unplugged)", "concert0000", "Other Song")), { kind: "missing" });
  assert.deepEqual(await opens("Song (Live)", row("Hits (Live)", "concert0000", "Song (Remix)")), { kind: "missing" });
  assert.deepEqual(await opens("Live Forever", row("", "plain000000")), { kind: "found", url: "https://music.youtube.com/watch?v=plain000000" });
});

test("the Spotify album reader only tolerates network failures", async () => {
  await assert.rejects(fromLink(spotify, () => { throw new Error("broken request"); }, [vocal]), /broken request/);
});

test("an unavailable or unnamed Spotify release leaves the known song alone", async () => {
  const track = { type: "track" as const, title: "Song", artist: "Band" };
  for (const page of [{ status: 404 }, { text: "<html></html>" }]) {
    const net = internet([[spotify, page]]);
    const apis = new Apis(net.fetch, "US");
    assert.deepEqual(await apis.withSpotifyAlbum(track, spotify, new AbortController().signal), track);
    assert.deepEqual(net.asked, [spotify]);
  }
});

test("only a Spotify song headed for a YouTube search needs the track page", async () => {
  const track = linkFor(spotify);
  const release = linkFor(spotify.replace("/track/", "/album/"));
  assert.ok(track && release);
  const item = { title: "Song", artist: "Band", type: "track" };
  const embed = spotifyEmbed("Song", "Band");
  const net = internet([
    ["https://open.spotify.com/embed/track/", embed],
    ["https://open.spotify.com/embed/album/", spotifyAlbumEmbed("Hits", "Band")],
  ]);
  const apis = new Apis(net.fetch, "US");
  assert.deepEqual(await resolveMetadata(track, net.fetch, apis, "youtube"), { ...item, spotifyTrackUrl: spotify });
  assert.deepEqual(await resolveMetadata(track, net.fetch, apis, "deezer"), item);
  assert.equal((await resolveMetadata(release, net.fetch, apis, "youtubemusic"))?.title, "Hits");
  const empty = internet([["https://open.spotify.com/embed/track/", "<html></html>"]]);
  assert.equal(await resolveMetadata(track, empty.fetch, apis, "youtubemusic"), null);
});

test("a whole concert label identifies a show, a word in a name does not", () => {
  for (const name of [" Unplugged ", " Live Ver ", "ライブ", "ライヴバージョン", "라이브버전", "라이브", "Hits (  Live   )", "Hits (  Unplugged  )"]) {
    assert.equal(anotherAlbumTake(name, "Song"), true, name);
  }
  for (const name of ["Fieldwork Live", "Hits (Not Unplugged)", "Live Forever", "Happy MTV Unplugged", "Hits (At Home)", "Hits (Session)", "Hits (  Remastered )"]) {
    assert.equal(anotherAlbumTake(name, "Song"), false, name);
  }
  assert.equal(anotherAlbumTake("MTV Unplugged (Karaoke)", "Song (Karaoke)"), false);
  assert.equal(withoutFeaturing("Song ft. A - Side B"), "Song - Side B");
  assert.equal(withoutFeaturing("Song ft. A - Side B", false), "Song");
  assert.equal(withoutFeaturing("Song ft. A【Live】 - Remaster"), "Song【Live】 - Remaster");
  assert.equal(withoutFeaturing("Song ft.  - Live"), "Song");
});

test("words in a release name alone cannot supply a requested edition", async () => {
  const link = JSON.stringify({ results: [{ ...track, collectionName: "Sunset Special" }] });
  const other = row("Hits", "special0000", "Live Forever (Special)");
  const answer = await fromLink(apple, link, [other]);
  assert.ok(answer.kind === "go" && answer.how === "search");
});

test("a destination that only compares titles can still open the song", async () => {
  const answer = { results: [{ ...track, trackViewUrl: apple }] };
  const net = internet([["https://itunes.apple.com/search", JSON.stringify(answer)]]);
  const source = { title: track.trackName, artist: track.artistName, type: "track" as const };
  assert.deepEqual(await lookFor("applemusic", source, new Apis(net.fetch, "US")), { kind: "found", url: apple });
});

test("the whole concert word and its recording qualifiers matter in a title and on an album", () => {
  assert.equal(anotherAlbumTake("Hits (Unpluggedness)", "Song"), false);
  assert.equal(anotherAlbumTake("Hits (2026 Unplugged edit 2024)", "Song (Live)"), false);
  assert.equal(anotherAlbumTake("Hits (Unplugged Karaoke Version)", "Song (Live)"), true);
  assert.equal(anotherAlbumTake("Hits (Unplugged Karaoke Version)", "Song (Karaoke)"), false);
  assert.equal(anotherAlbumTake("Hits (ピアノ)", "Song ピアノ"), false);
  assert.equal(anotherAlbumTake("Hits (ピアノ)", "Song"), true);
});

test("concert labels can name a venue, a year or how the show was recorded", () => {
  for (const tag of [
    "Vivo", "Directo", "En Vivo", "Ao Vivo", "En Directo", "2026 ライブ", "Live 2024",
    "Live at Wembley", "Live from London", "Live in Tokyo", "Live on Air", "Live Performance",
    "Live Version", "Live Ver.", "Live Recording", "Live Session", "Live Tour",
    "MTV Unplugged at Home", "MTV Unplugged in Rome", "MTV Unplugged from LA", "MTV Unplugged Live 2023",
  ]) {
    assert.equal(anotherAlbumTake(`Hits (${tag})`, "Song"), true, tag);
    assert.equal(anotherAlbumTake(`Hits (${tag})`, "Song (Live)"), false, tag);
  }
  for (const album of ["Hits - ", "Hits -Live", "Hits- Live", "Hits (MTV Unplugged 2000)", "Hits (特別アンプラグド)"]) {
    assert.equal(anotherAlbumTake(album, "Song"), false, album);
  }
  assert.equal(anotherAlbumTake("Hits) (Live)", "Song"), true);
  assert.equal(anotherAlbumTake("Hits (Live Unplugged)", "Song (Live)"), false);
});

test("a recording kind keeps its meaning when one service translates it", () => {
  for (const [albumTag, songTag] of [
    ["Karaoke", "カラオケ"], ["Off Vocal", "Instrumental"], ["Off Voice", "伴奏"],
    ["KTV", "Karaoke"], ["2 ライブ リミックス", "Remix"], ["アコースティック", "Acoustic"],
    ["カバー", "Cover"], ["ピアノ", "Piano"], ["ギター", "Guitar"], ["オルゴール", "Orgel"],
    ["アカペラ", "A Cappella"], ["ショートサイズ", "TV Size"], ["Short", "TV Edit"],
    ["TVバージョン", "TV Size"], ["TV Size", "TVバージョン"],
    ["En Vivo KTV", "Karaoke"], ["2023 インスト", "Instrumental"],
  ] as const) {
    const album = `Hits (${albumTag})`;
    assert.equal(anotherAlbumTake(album, "Song"), true, album);
    assert.equal(anotherAlbumTake(album, `Song ${songTag}`), false, album);
  }
  assert.equal(anotherAlbumTake("Hits (Off Vocal Version)", "Song Off Vocal"), false);
  assert.equal(anotherAlbumTake("Hits (Live)", "Song (En Vivo Karaoke)"), false);
  assert.equal(anotherAlbumTake("Hits (Live)", "Song (Live (Piano))"), false);
});

test("outside a tag, the two words of a TV edit must each appear in the title", () => {
  assert.equal(anotherAlbumTake("Hits (Short)", "Song TV Size"), false);
  assert.equal(anotherAlbumTake("Hits (Short)", "Song TV"), true);
  assert.equal(anotherAlbumTake("Hits (Short)", "Song TVSize"), true);
});

test("a backing track of an unplugged show cannot stand for the show", () => {
  for (const suffix of ["Versions", "Ver.", "Edit", "バージョン", "버전", "2023"]) {
    const album = `Hits (Unplugged Karaoke ${suffix})`;
    assert.equal(anotherAlbumTake(album, "Song (Live)"), true, suffix);
    assert.equal(anotherAlbumTake(album, "Song (Acoustic)"), true, suffix);
    assert.equal(anotherAlbumTake(album, "Song (Karaoke)"), false, suffix);
  }
  for (const tag of ["Off Vocal", "Off Voice", "Remixes", "Covers", "Instrumentals", "Inst"]) {
    assert.equal(anotherAlbumTake(`Hits (Unplugged ${tag})`, "Song (Live)"), true, tag);
  }
  assert.equal(anotherAlbumTake("Hits (Unplugged (Acoustic))", "Song (Live)"), true);
  assert.equal(anotherAlbumTake("Hits", "Song (Live)", undefined, "Song (Unplugged (Acoustic))"), true);
  assert.equal(anotherAlbumTake("Hits (Live Acoustic (Demo))", "Song (Acoustic)"), true);
});

test("an edition word or a credit may follow the recording kind", () => {
  for (const suffix of ["Version", "Ver.", "Edit", "Edition", "by Sam"]) {
    assert.equal(anotherAlbumTake(`Hits (Radio Karaoke ${suffix})`, "Song"), true, suffix);
  }
  assert.equal(anotherAlbumTake("Hits (Radio Karaoke (TV))", "Song"), false);
  assert.equal(anotherAlbumTake("Hits (Acoustic (Cover))", "Song (Cover)"), false);
  assert.equal(anotherAlbumTake("Hits - Demo - Cover", "Song (Cover)"), true);
});

test("an album can spell out the same take as the title in another language", () => {
  for (const [album, song] of [
    ["Hits (Karaoke)", "Song Karaoke"],
    ["Hits (Cover)", "Song Cover"],
    ["Hits (ライブ伴奏)", "Song (Instrumental)"],
    ["Hits (Off Vocal Version)", "Song (Instrumental)"],
    ["Hits (Vivo Buenos Aires)", "Song (Live)"],
    ["Hits (マイUnplugged)", "Song (Live)"],
    ["Hits (Live at Piano Bar)", "Piano Song (Live)"],
  ] as const) {
    assert.equal(anotherAlbumTake(album, song), false, album);
    assert.equal(anotherAlbumTake(album, "Song"), true, album);
  }
});

test("dates in concert tags are separate words and do not join two halves of a tag", () => {
  assert.equal(anotherAlbumTake("Hits (Live 1988)", "Song"), true);
  for (const tag of ["Live 1988th", "Live hall2", "ラ1イブ", "カ2ラオケ", "MTV Special Unplugged"]) {
    assert.equal(anotherAlbumTake(`Hits (${tag})`, "Song"), false, tag);
  }
});

test("a live title can still name an instrument outside its tags", () => {
  assert.equal(anotherAlbumTake("Hits (Piano)", "Piano Song (Live)", undefined, "Song (Live)"), false);
  assert.equal(anotherAlbumTake("Hits (Acoustic)", "Piano Song (Live)", undefined, "Song (Live)"), true);
});

test("an album can name a remix in a different case but must keep its name", () => {
  assert.equal(sameRecording("Song (Remix)", "Song", "Hits (remix)"), true);
  assert.equal(sameRecording("Song (Straße Remix)", "Song", "HITS (STRAẞE REMIX)"), true);
  assert.equal(sameRecording("Song (Straße Remix)", "Song", "HITS (STRASSE REMIX)"), false);
});

test("an album can still identify a concert after its guest or remaster label is removed", () => {
  for (const name of ["Hits ((feat. Jane) Unplugged)", "Hits (Unplugged - Remastered)"]) {
    assert.equal(anotherAlbumTake(name, "Song"), true, name);
    assert.equal(anotherAlbumTake(name, "Song (Live)"), false, name);
  }
});

test("a slow Spotify page cannot use up YouTube's search time or hide the right take", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const search = "https://music.youtube.com/youtubei/v1/search";
  const rows = { contents: { sectionListRenderer: { contents: [{ musicShelfRenderer: { contents: [vocal, instrumental] } }] } } };
  for (const saysAlbum of [true, false]) {
    let page: AbortSignal | undefined;
    const net = internet([
      ["https://open.spotify.com/embed/track/", spotifyEmbed("Live Forever", "AC/DC", 90_000)],
      [spotify, (_, init) => {
        page = init?.signal;
        return new Promise<string>((resolve) => {
          if (saysAlbum) setTimeout(() => resolve('<meta property="og:description" content="AC/DC · Hits (Instrumental) · Song · 2026"/>'), 2_499);
        });
      }],
      [search, JSON.stringify(rows)],
    ]);
    const opening = decide(spotify, "youtubemusic", { fetch: net.fetch, country: "US" });
    await new Promise<void>((turn) => setImmediate(turn));
    assert.ok(net.asked.some((url) => url.startsWith(search)), "search while the page is still answering");
    assert.equal(page?.aborted, false);
    t.mock.timers.tick(2_499);
    await new Promise<void>((turn) => setImmediate(turn));
    assert.equal(page?.aborted, saysAlbum);
    t.mock.timers.tick(1);
    assert.equal(page?.aborted, true);
    const id = saysAlbum ? "backing0000" : "vocals00000";
    assert.deepEqual(await opening, { kind: "go", how: "exact", url: "https://music.youtube.com/watch?v=" + id });
    assert.equal(net.asked.length, 3);
  }
});

test("a song's title cannot stand in for a missing artist, even for a self-titled song", async () => {
  for (const title of ["Live Forever", "AC/DC"]) {
    const missing = row("Hits", "wrong000000", title);
    missing.musicResponsiveListItemRenderer.flexColumns.pop();
    assert.deepEqual(await opens(title, missing), { kind: "missing" }, title);
    const credited = row("Hits", "vocals00000", title);
    assert.deepEqual(await opens(title, missing, credited), { kind: "found", url: "https://music.youtube.com/watch?v=vocals00000" });
  }
});

test("a self-titled solo recording still needs an artist in the search result", async () => {
  const missing = row("Hits", "wrong000000", "Rain");
  missing.musicResponsiveListItemRenderer.flexColumns.pop();
  const page = { contents: { sectionListRenderer: { contents: [{ musicShelfRenderer: { contents: [missing] } }] } } };
  const net = internet([["https://music.youtube.com/youtubei/v1/search", JSON.stringify(page)]]);
  const metadata = { type: "track" as const, title: "Rain", artist: "Rain" };
  assert.deepEqual(await lookFor("youtubemusic", metadata, new Apis(net.fetch, "US")), { kind: "missing" });
});

test("a live recording keeps live presentations and reissue mixes while rejecting other cuts and mixes", () => {
  for (const album of ["Live at X", "Acústico MTV", "Album (Acústico MTV)"]) {
    assert.equal(sameRecording("Song (Ao Vivo)", "Song (Acústico MTV) (Ao Vivo)", album), true, album);
    assert.equal(sameRecording("Song (Ao Vivo)", "Song (MTV Acústico) (Ao Vivo)", album), true, album);
    assert.equal(sameRecording("Song (Ao Vivo)", "Song (Acústico) (Ao Vivo)", album), false, album);
  }
  for (const accepted of [
    "Song (Live ver.)", "Song (Live) (ライブver.)", "Song (Live) - 1999 Mix", "Song (Live) - 2023 Mix",
    "Song (Live) - Stereo Mix", "Song (Live) - Mono Mix", "Song (Live)",
  ]) {
    assert.equal(sameRecording("Song (Live)", accepted, "Live at X"), true, accepted);
  }
  assert.equal(sameRecording("Short Story (Live)", "Short Story (Live ver.)", "Live at X"), true);
  assert.equal(sameRecording("Little Mix (Live)", "Little Mix (Live)", "Live at X"), true);
  assert.equal(sameRecording("Little Mix (Live)", "Little Mix (Live) (Club Mix)", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) (feat. Little Mix)", "Live at X"), true);
  assert.equal(sameRecording("Song (Live) (feat. Little Mix)", "Song (Live) (Club Mix)", "Live at X"), false);
  assert.equal(sameRecording("Song (Live) (Short Version)", "Song (Live) (Short Version)", "Live at X"), true);
  assert.equal(sameRecording("Song (Live) (Short Version)", "Song (Live) (Club Mix)", "Live at X"), false);
  assert.equal(sameRecording("Song (Live) (Short Version)", "Song (Live) (Movie ver.)", "Live at X"), false);
  assert.equal(sameRecording("Song (Live) (Club Mix)", "Song (Live) (Short Version)", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. Guest（Club Mix）", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. ゲスト（Club Mix）", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. Guest（Movie ver.）", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. ゲスト（Movie ver.）", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. Guest (Dance Mix)", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. Guest (Festival Mix)", "Live at X"), false);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. Guest（Alias）", "Live at X"), true);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. LM（Little Mix）", "Live at X"), true);
  assert.equal(sameRecording("Song (Live)", "Song (Live) feat. リトル・ミックス（Little Mix）", "Live at X"), true);
  assert.equal(sameRecording("Song (Live) (Club Mix)", "Song (Live) (Club Mix)", "Live at X"), true);
  assert.equal(sameRecording("Song", "Song (Live)", "Live at X", "Live at X"), true);
  assert.equal(sameRecording("Song", "Song (Live) (Club Mix)", "Live at X", "Live at X"), false);
  assert.equal(anotherAlbumTake("Hits (MTV Unplugged Live ver.)", "Song (Live)"), false);
  assert.equal(anotherAlbumTake("Hits (MTV Unplugged (2023 Mix))", "Song (Live)"), false);
  assert.equal(anotherAlbumTake("Hits (MTV Unplugged (Club Mix))", "Song (Live)"), true);
  assert.equal(anotherAlbumTake("Hits (MTV Unplugged (Movie ver.))", "Song (Live)"), true);
  assert.equal(anotherAlbumTake("Hits (MTV Unplugged (ライブver.))", "Song (Live)"), false);
  assert.equal(anotherAlbumTake("Hits (MTV Unplugged (Stereo Mix))", "Song (Live)"), false);
  for (const rejected of [
    "Song (Live) (Movie ver.)", "Song (Live Movie ver.)", "Song (Live) (Short ver.)", "Song (Live) (Short Version)",
    "Song (Live) (Short Edit)", "Song (Live) - Short Edit", "Song (Live) (TV ver.)",
    "Song (Live) (TV Size)", "Song (Live) (TVバージョン)", "Song (Live) (Club Mix)", "Song (Live Mix)", "Song (Live) - 1899 Mix",
    "Song (Live) (ver.)", "Song (Live) (mix)", "Song (Live) (TV Size Acústico MTV)",
  ]) {
    assert.equal(sameRecording("Song (Live)", rejected, "Live at X"), false, rejected);
  }
});

test("live YouTube Music lookups ignore guest credits containing mix and reject short edits", async () => {
  assert.deepEqual(
    await opens("Song (Live)", row("Live at X", "guestmix000", "Song (Live) (feat. Little Mix)")),
    { kind: "found", url: "https://music.youtube.com/watch?v=guestmix000" },
  );
  assert.deepEqual(
    await opens("Song (Live) (feat. Little Mix)", row("Live at X", "clubmix0000", "Song (Live) (Club Mix)")),
    { kind: "missing" },
  );
  for (const shortTitle of ["Song (Live) (Short Version)", "Song (Live) (Short Edit)"]) {
    assert.deepEqual(await opens("Song (Live)", row("Live at X", "short000000", shortTitle)), { kind: "missing" }, shortTitle);
  }
  assert.deepEqual(
    await opens("Song (Live) (Short Version)", row("Live at X", "clubmix0000", "Song (Live) (Club Mix)")),
    { kind: "missing" },
  );
  for (const wideCut of [
    "Song (Live) feat. Guest（Club Mix）",
    "Song (Live) feat. ゲスト（Club Mix）",
    "Song (Live) feat. Guest（Movie ver.）",
    "Song (Live) feat. ゲスト（Movie ver.）",
    "Song (Live) feat. Guest (Dance Mix)",
  ]) {
    assert.deepEqual(await opens("Song (Live)", row("Live at X", "widecut0000", wideCut)), { kind: "missing" }, wideCut);
  }
  for (const alias of [
    "Song (Live) feat. リトル・ミックス（Little Mix）",
    "Song (Live) feat. LM（Little Mix）",
  ]) {
    assert.deepEqual(
      await opens("Song (Live)", row("Live at X", "widealias00", alias)),
      { kind: "found", url: "https://music.youtube.com/watch?v=widealias00" },
      alias,
    );
  }
});

test("TVバージョン is treated as a short cut unless the source is also a short or TV cut", () => {
  for (const candidate of [
    "偽の歌 (TVバージョン)", "偽の歌 (TV・バージョン)", "偽の歌 (ＴＶバージョン)", "偽の歌 (TVﾊﾞｰｼﾞｮﾝ)", "偽の歌 (TVヴァージョン)",
  ]) {
    assert.equal(anotherAlbumTake("Fake Album", "Fake Song (Single Version)", undefined, candidate), true, candidate);
    assert.equal(sameRecording("Fake Song (Single Version)", candidate, "Fake Album"), false, candidate);
    for (const source of [
      "Fake Song (TV Size)", "Fake Song (TV Ver.)", "Fake Song (Short)",
      "Fake Song (TVバージョン)", "Fake Song TVバージョン", "Fake Song (TVヴァージョン)",
    ]) {
      assert.equal(anotherAlbumTake("Fake Album", source, undefined, candidate), false, `${source} -> ${candidate}`);
    }
  }
  assert.equal(sameRecording("Fake Song (TVバージョン)", "Fake Song (TVバージョン)", "Fake Album"), true);
  assert.equal(anotherAlbumTake("Fake Album", "Fake Song (Single Version)", undefined, "偽の歌 (TVアニメ「ライブ」オープニングテーマ)"), false);
  assert.equal(anotherAlbumTake("Fake Album", "Fake Song (Single Version)", undefined, "偽の歌 (TV主題歌)"), false);
});
