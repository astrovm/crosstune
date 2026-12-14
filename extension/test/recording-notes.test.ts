// What an em dash sets apart, and what it joins, as the app's RecordingNotes reads what follows it. Every name here is
// made up, and every word is written out rather than taken from the lists in names.ts, so a word dropped there shows.

import assert from "node:assert/strict";
import { test } from "node:test";
import { trailingVideoNoiseRegex } from "../src/captions.ts";
import { bareTitle, same, sameVersion } from "../src/names.ts";

/** What [bareTitle] leaves of each title, keyed by the title, so a failure names the title it failed on. */
function bare(titles: string[]): Record<string, string> {
  return Object.fromEntries(titles.map((title) => [title, bareTitle(title)]));
}

/** Each title mapped to [kept]. */
function each(titles: string[], kept: (title: string) => string): Record<string, string> {
  return Object.fromEntries(titles.map((title) => [title, kept(title)]));
}

/** "Love—Live" is "Love": the note goes. */
function cut(notes: string[]): void {
  const titles = notes.map((note) => `Love—${note}`);
  assert.deepEqual(bare(titles), each(titles, () => "Love"));
}

/** "Love—Hate" stays whole: the em dash joins two words. */
function kept(words: string[]): void {
  const titles = words.map((word) => `Love—${word}`);
  assert.deepEqual(bare(titles), each(titles, (title) => title));
}

// Each word a note can start with, alone and with digits written on it, "Live2". Digits on it also check the words a
// caption or an edition would find on their own: "Official2" or "Remastered2" are only notes by this list.
const MARKS = [
  "Cover", "Covers", "Covered", "Karaoke", "Unplugged", "MTV", "Session", "Sessions", "Concert", "Tour", "Remix", "Mix",
  "Instrumental", "Inst", "Acoustic", "Acústico", "Piano", "Pianos", "Guitar", "Guitars", "Bass", "Drum", "Drums", "Chords",
  "Tab", "Tabs", "Tutorial", "Lesson", "Practice", "Reaction", "Slowed", "Reverb", "Sped", "Nightcore", "8D", "Demo", "Medley",
  "Mashup", "AMV", "MMD", "Ver", "Tribute", "KTV", "Acapella", "Acappella", "Cappella", "Capella", "8bit", "Orgel", "Musicbox",
  "Live", "Vivo", "Directo", "Part", "Pt", "Reprise", "Interlude", "Extended", "Explicit", "Clean", "Original", "Album", "Single",
  "Radio", "Mono", "Stereo", "Remaster", "Remastered", "Recorded", "Stripped", "VIP", "MV", "Version", "Audio", "Video",
  "Visualizer", "Visualiser", "Official", "Lyric", "Lyrics", "Animated", "HD", "HQ", "4K",
  "カラオケ", "弾き語り", "歌ってみた", "演奏してみた", "弾いてみた", "叩いてみた", "ピアノ", "ギター", "カバー", "メドレー", "練習",
  "オルゴール", "アカペラ", "翻唱", "伴奏", "伴唱", "卡拉OK", "커버", "노래방", "ライブ", "라이브",
];

test("each word a note starts with sets an em dash apart on its own and with digits written on it, as in the app", () => {
  cut(MARKS);
  cut(MARKS.map((mark) => `${mark}2`));
  // As one word with another, "LiveCover", or after the digits it's written with, "4KLive".
  cut(["LiveCover", "カバーLive", "4KLive", "Live2019", "Live𝟐𝟎𝟏𝟗", "LIVE", "Acustico"]);
  // A letter that starts none, or one that isn't a mark's next, ends the word as a note.
  kept(["Hate", "Livex", "HLive", "2Live", "XLive", "LiveHate", "Lives", "Remixed", "Covering", "Pian", "4", "2019"]);
  // Spaced, a dash sets any word apart; unspaced, an en dash or a hyphen never does, and without a dash nothing goes.
  assert.deepEqual(bare(["Love — Hate", "Love – Hate", "Love - Hate", "Love\u00a0—\u00a0Hate", "Love\t—\tHate"]), {
    "Love — Hate": "Love", "Love – Hate": "Love", "Love - Hate": "Love", "Love\u00a0—\u00a0Hate": "Love", "Love\t—\tHate": "Love",
  });
  const joined = ["Love–Live", "Love-Live", "Love -Live", "Love- Live", "Love Live", "Live Love", "Love—Hate", "Love —Hate", "Love— Hate"];
  assert.deepEqual(bare(joined), each(joined, (title) => title));
  assert.deepEqual(bare(["Love —Live", "Love— Live"]), { "Love —Live": "Love", "Love— Live": "Love" });
});

test("after a word a note starts with, only the words that go with one, digits, or a place follow, as in the app", () => {
  // Each with digits before it, so a place reads as any other word.
  const qualifiers = [
    "a", "en", "ao", "re", "at", "in", "of", "by", "from", "the", "and", "to", "with", "version", "ver", "edit", "record", "original",
    "album", "single", "short", "radio", "recorded", "stripped", "alternate", "extended", "take", "s", "up", "off", "vocal", "full",
    "music", "clip", "club", "studio", "acustica", "akustik",
  ];
  cut(qualifiers.map((word) => `Live 2 ${word}`));
  cut(["Live 2", "Live 2 3", "Remix 2 Radio Edit", "Live at", "Live 2 at the"]);
  kept(["Live 2 Hate", "Live 2 at Wembley", "Live Hate", "Live the Wembley", "Live with Wembley", "Live to Wembley", "Live 2 Version Hate"]);
  // A place right after it needs nothing more known: what's after a place names it.
  cut(["Live at Wembley", "Live in Paris", "Live from Hell", "Live by Request", "Live of Sorts", "2019 Live at Wembley", "en vivo at Wembley"]);
  // A place leads nothing on its own, and nor does a word that only goes with a note.
  kept(["at Wembley", "from Wembley", "in Paris", "by Request", "of Sorts", "the", "the 2", "at", "Edit", "Wembley Live"]);
});

test("a year or the word a mark goes with can lead a note, each with its own mark only, as in the app", () => {
  cut(["en vivo", "ao vivo", "a cappella", "a capella", "re recorded", "music video", "En Vivo 2", "2019 Live", "２０１９ Live", "𝟐𝟎𝟏𝟗 Live"]);
  kept([
    "en cappella", "ao recorded", "a vivo", "re video", "music recorded", "en live", "ao live", "a live", "re live", "music live",
    "the vivo", "the cappella", "the capella", "the recorded", "the video", "en", "a", "re", "music",
    "201 Live", "20190 Live", "2019 Hate", "2019 Edit", "2019 the", "2019 2020 Live", "2019", "Hate 2019 Live",
  ]);
});

test("a descriptor and what it ends on, or a version its first word owns, is a note, as in the app", () => {
  cut([
    "Club Mix", "Club Version", "Club Ver", "Club Take", "Club Edit", "Club Recorded", "Alternate Take", "Akustik Version",
    "Acustica Version", "Studio Version", "Club Mix 2", "Studio Alternate Take", "Club Mix 2019 2020",
  ]);
  kept(["Hate Mix", "Club", "Club 2", "Club Hate Mix", "Club Live", "Club Remix", "Club Version Hate", "Alternate", "Hate Club Mix"]);
  cut(["Taylor's Version", "Taylor’s Version", "Taylor's Version 2", "Taylor's Club Mix", "Taylor's Take", "Taylor's Edit"]);
  kept([
    "Taylors Version", "Taylor s Version", "'s Version", "Taylor Swift's Version", "Taylor's Hate Version", "Taylor 'Version",
    "A's 's Version", "Taylor's", "Taylor's Hate", "Taylor's Live", "Taylor`s Version",
  ]);
});

test("a credit to the song's own singer or a quoted place it's from is a note, with something after it, as in the app", () => {
  cut([
    "In the Style of Q", "Made Famous by Q", "Originally Performed by Q", "Originally by Q", "Made Popular by Q", "Cover of Q",
    'From "Movie"', "From 'Movie'", "from \"A\"",
  ]);
  kept([
    "Originally by", "In the Style of", "Made Famous", "Made Popular", "Originally Hate Q", "In the Style Q", "Made Popular Q",
    "Originally Performed Q", "Popular by Q", "Famous by Q", "Style of Q", "Performed by Q",
    "From Movie", "From “Movie”", "Movie 'From'", "Hate From 'Movie'",
  ]);
});

test("a language's version, in its English name or its own, is a note, but not a dialect the runtime doesn't name, as in the app", () => {
  cut([
    "Spanish Version", "English Ver", "Japanese Version 2", "Español Version", "Spanish English Version", "Spanish Radio Version",
    "Spanish Version2", "Portuguese Version", "Deutsch Version", "Français Version", "Scottish Gaelic Version",
    "中文 Version", "日本語 Version", "한국어 Version", "SpanishVersion", "Spanishversion2", "SpanishVersion12", "FrenchVersion",
    "EnglishVersion𝟐", "Hindi Ver 2",
  ]);
  kept([
    "Hate Version", "Version Spanish", "Spanish Hate Version", "Spanish", "Spanish Radio", "Radio Spanish Version", "Spanish 2",
    "Spanish Version Hate", "Hateversion", "Englishver", "English 2Version", "EnglishClassic",
    "Mandarin Version", "Cantonese Version", "Brazilian Portuguese Version", "Latino Version", "Español Latino Version",
    // A code the runtime has no name for names no language.
    "Undefined Version",
  ]);
});

test("a language's English name is a note in a browser set to another language too", async () => {
  // A browser names languages in its own language unless asked for English: German here, for a copy of names.ts of its own.
  const named = Intl.DisplayNames;
  class German extends named {
    constructor(locales: string | string[] | undefined, options: Intl.DisplayNamesOptions) {
      super(locales === undefined || locales.length === 0 ? ["de"] : locales, options);
    }
  }
  Object.defineProperty(Intl, "DisplayNames", { value: German, configurable: true, writable: true });
  try {
    const names = (await import(new URL("../src/names.ts?german", import.meta.url).href)) as typeof import("../src/names.ts");
    assert.equal(names.bareTitle("Love—Spanish Version"), "Love");
    assert.equal(names.bareTitle("Love—Spanisch Version"), "Love—Spanisch Version");
  } finally {
    Object.defineProperty(Intl, "DisplayNames", { value: named, configurable: true, writable: true });
  }
});

test("a caption's word is a note when it's the whole word, whatever script the rest is in, as the app reads a word's edges", () => {
  cut([
    "Letra", "Oficial", "Officiel", "Offiziell", "Offizielles", "Ufficiale", "Oficjalny", "Resmi", "Videoclip", "Videoclipe",
    "Clipe", "Video Oficial", "VideoOficial", "Letra Oficial", "Клип", "Клипы", "Официальный", "رسمي", "كليب", "公式", "官方",
    "歌詞", "歌词", "公式MV", "MV公式", "Offiziellвидео",
  ]);
  // Letters of another script are a word's too, so "Official髭男dism" is one word, a name, with no caption in it.
  kept([
    "Officially", "Letras", "Oficialmente", "Clipes", "Videoclips", "Official髭男dism", "MVティザー", "Officialвидео", "髭VideoOficial",
    "ВидеоOficial", "LetraOficial", "VideoClipOficial",
  ]);
});

test("an edition or the film a song is from is set apart by an em dash too, as the app reads an edition there", () => {
  cut(["Theme Song", "OST", "主題歌", "挿入歌", "Remastered 2011", "2011 Remaster", "Mono"]);
  kept(["Theme", "Song Theme", "Hateost"]);
});

test("a video's caption said at the end of its title goes, after spaces, a bar or a dash, and only the whole caption", () => {
  const read = {
    "Song Official Video": "Song", "Song-Official Video": "Song", "Song | Official Video": "Song", "Song |  Official Video": "Song",
    "Song |Official Video": "Song", "Song – Official Audio": "Song", "Song Official  Video": "Song", "Song Official Music Video": "Song",
    "Song Official Music  Video": "Song", "Song Official Lyric Video": "Song", "Song Official Lyric  Video": "Song",
    "Song Official Visualizer": "Song", "Song Official Visualiser": "Song", "Song Lyric Video": "Song", "Song Lyric  Video": "Song",
    "Song Music Video": "Song", "Song Music  Video": "Song", "Song Animated Video": "Song", "Song Animated  Video": "Song",
    "Song Video Oficial": "Song", "Song VideoOficial": "Song", "Song Video  Oficial": "Song", "Song Video Clip": "Song",
    "Song VideoClip": "Song", "Song Video Clip Oficial": "Song", "Song Video Clip  Oficial": "Song", "Song Audio Oficial": "Song",
    "Song Audio  Oficial": "Song", "Song OFFICIAL VIDEO  ": "Song",
    // Not the whole caption, not at the end, or not a word of its own: it stays.
    "Song Official": "Song Official", "Song Video": "Song Video", "Song Official Video Live": "Song Official Video Live",
    "Song Officialvideo": "Song Officialvideo", "Song Official Musicvideo": "Song Official Musicvideo",
    "Song Official Visualiter": "Song Official Visualiter", "Song Lyricvideo": "Song Lyricvideo", "Song Musicvideo": "Song Musicvideo",
    "Song Animatedvideo": "Song Animatedvideo", "Song AudioOficial": "Song AudioOficial", "Song Video ClipOficial": "Song Video ClipOficial",
    "SongOfficial Video": "SongOfficial Video", "Song / Official Video": "Song /",
  };
  assert.deepEqual(each(Object.keys(read), (title) => title.replace(trailingVideoNoiseRegex, "")), read);
});

test("what an em dash sets apart is read up to the next dash or bracket that opens, and a tag is read before it", () => {
  assert.deepEqual(bare([
    "Love—Live (Hate)", "Love—Live) Hate", "Love—Live—Hate", "Love—Hate—Live", "Love—Live【Hate】", "Love—Hate（Live）",
    "Love—Live – Hate", "Love - Live–Hate", "X—Hate", "—Live (Remix)", "(Live)", "  Love (Live)  ", "Echo (Live Tonight",
    "X(Live) Hate", ")(Live)", "Love——Live", "Love — — Live",
  ]), {
    "Love—Live (Hate)": "Love", "Love—Live) Hate": "Love—Live) Hate", "Love—Live—Hate": "Love", "Love—Hate—Live": "Love—Hate",
    "Love—Live【Hate】": "Love", "Love—Hate（Live）": "Love—Hate", "Love—Live – Hate": "Love",
    // An unspaced en dash is a dash still: the last one, it sets nothing apart and hides the one before it, as main's pattern.
    "Love - Live–Hate": "Love - Live–Hate",
    "X—Hate": "X—Hate", "—Live (Remix)": "—Live", "(Live)": "(Live)", "  Love (Live)  ": "Love", "Echo (Live Tonight": "Echo (Live Tonight",
    "X(Live) Hate": "X(Live) Hate", ")(Live)": ")", "Love——Live": "Love",
    // A spaced em dash right before where the last tag started has no space after it any more, as the app reads it.
    "Love — — Live": "Love —",
  });
});

test("a note an em dash sets apart says which version it is, as one in brackets does", () => {
  assert.equal(sameVersion("Love—Live", "Love (2019 Live)"), true);
  assert.equal(sameVersion("Love—Spanish Version", "Love (2020 Spanish Version)"), true);
  assert.equal(sameVersion("Love—Live", "Love"), false);
  assert.equal(sameVersion("Love—Hate", "Love (2019 Hate)"), false);
  assert.equal(sameVersion("Love—Official髭男dism", "Love (2019 Official髭男dism)"), false);
  assert.equal(same("Love—Live", "Love (Live)"), true);
});

test("a name of signs only is told apart by its signs, spaces aside, and a name of words by its words alone", () => {
  assert.equal(same("÷", "+"), false);
  assert.equal(same("÷ (Deluxe)", "+ (Deluxe)"), false);
  assert.equal(same("÷ +", "+ ÷"), false);
  assert.equal(same("÷ +", "÷+"), true);
  assert.equal(same("÷—Live", "÷"), false);
  assert.equal(same("Love", "LOVE!"), true);
  assert.equal(same("Love—Live", "love live"), true);
});
