import assert from "node:assert/strict";
import { test } from "node:test";
import { findLyrics, parseLrc, type Lyrics, type Song } from "../src/lyrics.ts";
import { artistInside, artistNames, artists, bandName, creditsArtist, leadArtist, wholeArtist } from "../src/names.ts";
import { fixture, internet, type Answer, type Internet } from "./support.ts";

const LRCLIB = "https://lrclib.net/api/search";
const YTM_NEXT = "https://music.youtube.com/youtubei/v1/next";
const YTM_BROWSE = "https://music.youtube.com/youtubei/v1/browse";
const YTM_SEARCH = "https://music.youtube.com/youtubei/v1/search";
const NETEASE_SEARCH = "https://music.163.com/api/search/get";
const NETEASE_LYRIC = "https://music.163.com/api/song/lyric";
const LETRAS_SEARCH = "https://solr.sscdn.co/letras/m1/";
const LETRAS_PAGE = "https://www.letras.com/mercedes-sosa/37544/";

const AFRICA: Song = { title: "Africa", artist: "Toto", lengthMs: 295_000 };
const FIRST_LINE = "Paper boats along the river";

/** Every source, each answering that it has nothing, unless a route before it says otherwise. */
const nothing: [string, Answer][] = [
  [LRCLIB, "[]"],
  [YTM_SEARCH, "{}"],
  [NETEASE_SEARCH, '{"result":{"songs":[]},"code":200}'],
  [LETRAS_SEARCH, 'LetrasSug({"response":{"docs":[]}})'],
  ["https://genius.com/api/search/multi", '{"response":{"sections":[]}}'],
];

const find = (song: Song, net: Internet): Promise<Lyrics> => findLyrics(song, net.fetch, { pause: async () => {} });

function found(lyrics: Lyrics): Extract<Lyrics, { kind: "found" }> {
  assert.equal(lyrics.kind, "found");
  return lyrics as Extract<Lyrics, { kind: "found" }>;
}

test("LRCLIB's words timed for this recording are the answer, and no one else is asked", async () => {
  const net = internet([[LRCLIB, fixture("lrclib-search.json")]]);
  const lyrics = found(await find(AFRICA, net));
  assert.equal(lyrics.source, "lrclib");
  assert.deepEqual(lyrics.lines[0], { timeMs: 10_500, text: FIRST_LINE });
  assert.equal(lyrics.lengthMs, 295_000);
  assert.equal(net.asked.length, 1);
  assert.match(net.asked[0] ?? "", /track_name=Africa&artist_name=Toto/);
});

test("of two timed copies, the one as long as the song playing wins", async () => {
  const net = internet([[LRCLIB, fixture("lrclib-search.json")]]);
  assert.equal(found(await find({ ...AFRICA, lengthMs: 340_000 }, net)).lines[0]?.timeMs, 40_500);
});

test("a late duration uses the same LRCLIB ranking as a fresh search, including the last sung line", async () => {
  const row = { trackName: "Africa", artistName: "Toto" };
  const net = internet([[LRCLIB, JSON.stringify([
    { ...row, duration: 0, syncedLyrics: "[00:11]First" },
    { ...row, duration: 295.001, syncedLyrics: "[00:10]Other\n[04:55.00]Last\n[04:56]♪" },
  ])]]);
  const sheet = found(await find({ title: AFRICA.title, artist: AFRICA.artist }, net));
  assert.equal(sheet.lengthMs, undefined);
  for (const ms of [294999, 295000, 298001, 298002]) {
    const fresh = found(await find({ ...AFRICA, lengthMs: ms }, net));
    assert.equal(sheet.prefersOther?.(ms), fresh.words !== sheet.words);
  }
});

test("another artist's song of the same name, or another version, is not this one", async () => {
  const net = internet([[LRCLIB, fixture("lrclib-search.json")], ...nothing]);
  const lyrics = await find({ title: "Africa", artist: "Weezer", lengthMs: 280_000 }, net);
  assert.deepEqual(lyrics, { kind: "none" });
});

test("LRCLIB's name header on plain words is left out", async () => {
  const row = { trackName: "Africa", artistName: "Toto", plainLyrics: `Artist: Toto\nTitle: Africa\n${FIRST_LINE}` };
  const net = internet([[LRCLIB, JSON.stringify([row])], ...nothing.slice(1)]);
  assert.equal(found(await find(AFRICA, net)).words, FIRST_LINE);
});

test("a line that's a web address is an ad, not the song's", async () => {
  const row = { trackName: "Africa", artistName: "Toto", plainLyrics: `${FIRST_LINE}\nGet more at www.example.com` };
  const net = internet([[LRCLIB, JSON.stringify([row])], ...nothing.slice(1)]);
  assert.equal(found(await find(AFRICA, net)).words, FIRST_LINE);
});

test("a contributor's mark for the music is a pause, not words", async () => {
  const row = { trackName: "Africa", artistName: "Toto", duration: 295, syncedLyrics: `[00:00.32] ♪♪𝓜𝓾𝓼𝓲𝓬♪♪\n[00:10.00] ${FIRST_LINE}\n[00:15.00] ♫\n[00:20.00] Music` };
  const net = internet([[LRCLIB, JSON.stringify([row])]]);
  const lyrics = found(await find(AFRICA, net));
  assert.deepEqual(lyrics.lines.map((line) => line.text), ["", FIRST_LINE, "", "Music"]);
  assert.equal(lyrics.words, `${FIRST_LINE}\nMusic`);
});

test("a sheet ending after playback cannot block another source with usable timing", async () => {
  const beyond = { trackName: "Africa", artistName: "Toto", syncedLyrics: "[00:10.00]One\n[04:50.00]Last" };
  const player = { ...AFRICA, lengthMs: 272_000, videoId: "FTQbiNvZqaY" };
  const net = internet([
    [LRCLIB, JSON.stringify([beyond])],
    [YTM_NEXT, fixture("ytm-next-lyrics.json")],
    [YTM_BROWSE, fixture("ytm-browse-lyrics-timed.json")],
  ]);
  assert.equal(found(await find(player, net)).source, "youtube_music");
});

test("a second LRCLIB copy can fit when the first runs past the recording", async () => {
  const bad = { trackName: "Africa", artistName: "Toto", syncedLyrics: "[00:10.00]One\n[04:56.00]Last" };
  const good = { ...bad, syncedLyrics: "[00:10.00]Right\n[04:55.00]Last" };
  const net = internet([[LRCLIB, JSON.stringify([bad, good])]]);
  const answer = found(await find(AFRICA, net));
  assert.equal(answer.lines[0]?.text, "Right");
  assert.equal("lengthMs" in answer, false);
});

test("YouTube Music's words are asked next, for the video playing, and its timing is kept", async () => {
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_NEXT, fixture("ytm-next-lyrics.json")],
    [YTM_BROWSE, (_url, init) => {
      assert.match(init?.body ?? "", /ANDROID_MUSIC/);
      assert.match(init?.body ?? "", /MPLYt_OmZ6OuUbt2B/);
      return fixture("ytm-browse-lyrics-timed.json");
    }],
  ]);
  const lyrics = found(await find({ ...AFRICA, lengthMs: 272_000, videoId: "FTQbiNvZqaY" }, net));
  assert.equal(lyrics.source, "youtube_music");
  assert.equal(lyrics.lines[0]?.text, FIRST_LINE);
  assert.equal(lyrics.lines[0]?.timeMs, 10_500);
  // Where nothing is sung it says so with a note, which is a pause.
  assert.equal(lyrics.lines.at(-1)?.text, "");
  assert.equal(lyrics.lengthMs, 272_000);
  assert.ok(!lyrics.words.includes("♪"));
});

test("a YouTube Music lyrics page without a matching video cannot supply a preview length", async () => {
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_NEXT, JSON.stringify({ browseId: "MPLYt_OmZ6OuUbt2B" })],
    [YTM_BROWSE, fixture("ytm-browse-lyrics-timed.json")],
    [NETEASE_SEARCH, "{}"],
  ]);
  const answer = found(await find({ ...AFRICA, lengthMs: 30_000, videoId: "FTQbiNvZqaY" }, net));
  assert.equal(answer.source, "youtube_music");
  assert.equal(answer.lines[0]?.text, FIRST_LINE);
  assert.equal("lengthMs" in answer, false);
  assert.equal(answer.prefersOther?.(295000), false, "the player supplied the video ID");
});

test("with no video to go by, YouTube Music's search finds it", async () => {
  const row = {
    musicResponsiveListItemRenderer: {
      playlistItemData: { videoId: "FTQbiNvZqaY" },
      flexColumns: [
        { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: "Africa" }] } } },
        { musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text: "Toto" }, { text: " • " }, { text: "Toto IV" }, { text: " • " }, { text: "4:32" }] } } },
      ],
    },
  };
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_SEARCH, JSON.stringify({ contents: [row] })],
    [YTM_NEXT, fixture("ytm-next-lyrics.json")],
    [YTM_BROWSE, fixture("ytm-browse-lyrics-timed.json")],
  ]);
  assert.equal(found(await find({ title: "Africa", artist: "Toto" }, net)).source, "youtube_music");
});

test("NetEase's words come without its credits, timed", async () => {
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, fixture("netease-search.json")],
    [NETEASE_LYRIC, fixture("netease-lyric.json")],
  ]);
  const lyrics = found(await find(AFRICA, net));
  assert.equal(lyrics.source, "netease");
  assert.equal(lyrics.lengthMs, 295000);
  assert.deepEqual(lyrics.lines[0], { timeMs: 10_500, text: FIRST_LINE });
  assert.ok(!lyrics.words.includes("作词"));
  const request = net.asked.find((url) => url.startsWith(NETEASE_LYRIC));
  assert.ok(request);
  const params = new URL(request).searchParams;
  assert.equal(params.get("id"), "2016009");
  assert.equal(params.get("lv"), "1");
});

test("one NetEase match without a duration has no other recording to choose", async () => {
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, fixture("netease-search.json").replace("295000", "0")],
    [NETEASE_LYRIC, fixture("netease-lyric.json")],
  ]);
  const lyrics = found(await find(AFRICA, net));
  assert.equal(lyrics.lengthMs, undefined);
  assert.equal(lyrics.prefersOther?.(295000), false);
});

test("a missing NetEase lyric object leaves the earlier plain words available", async () => {
  for (const reply of ["null", "{}"]) {
    const net = internet([
      [LRCLIB, JSON.stringify([{ trackName: "Africa", artistName: "Toto", plainLyrics: "Fallback" }])],
      [YTM_SEARCH, "{}"],
      [NETEASE_SEARCH, fixture("netease-search.json")],
      [NETEASE_LYRIC, reply],
    ]);
    assert.equal(found(await find(AFRICA, net)).words, "Fallback");
  }
});

test("NetEase's own note for an instrumental says it has no words", async () => {
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, fixture("netease-search.json")],
    [NETEASE_LYRIC, JSON.stringify({ lrc: { lyric: "[00:01.00]纯音乐，请欣赏" }, code: 200 })],
    [LETRAS_SEARCH, 'LetrasSug({"response":{"docs":[]}})'],
    ["https://genius.com/api/search/multi", '{"response":{"sections":[]}}'],
  ]);
  assert.deepEqual(await find(AFRICA, net), { kind: "instrumental" });
});

function netEaseLyric(lyric: string): Internet {
  return internet([
    [LRCLIB, "[]"],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, fixture("netease-search.json")],
    [NETEASE_LYRIC, JSON.stringify({ lrc: { lyric }, code: 200 })],
    [LETRAS_SEARCH, 'LetrasSug({"response":{"docs":[]}})'],
    ["https://genius.com/api/search/multi", '{"response":{"sections":[]}}'],
  ]);
}

test("a NetEase line that only marks an instrumental is no words", async () => {
  const net = netEaseLyric("作词 : Ada Writer\n作曲 : Ada Writer\n[Instrumental]");
  assert.deepEqual(await find(AFRICA, net), { kind: "instrumental" });
  assert.deepEqual(await find(AFRICA, netEaseLyric("（instrumental）")), { kind: "instrumental" });
});

test("a NetEase instrumental mark between real lines is only a break", async () => {
  const lyric = "[00:10.00] First line of the song\n[00:20.00] [Instrumental]\n[00:30.00] Love this instrumental part\n[00:40.00] Second line of the song";
  const lyrics = found(await find(AFRICA, netEaseLyric(lyric)));
  assert.equal(lyrics.words, "First line of the song\nLove this instrumental part\nSecond line of the song");
  assert.equal(lyrics.lines.some((line) => line.text.includes("[Instrumental]")), false);
});

test("a credit NetEase opens with is left out, whatever its label", async () => {
  const only = await find(AFRICA, netEaseLyric("[00:01.00] 编程 : Player One"));
  assert.deepEqual(only, { kind: "none" });
  const lyrics = found(await find(AFRICA, netEaseLyric("[00:01.00] 人声 : Singer One\n[00:10.00] First line of the song")));
  assert.equal(lyrics.words, "First line of the song");
  // Who sings a line is a line, and one credit at the end can be sung.
  const kept = found(await find(AFRICA, netEaseLyric("[00:10.00] Chorus : Stay with me\n[00:20.00] First line of the song\n[00:40.00] Mastering : Someone")));
  assert.equal(kept.words, "Chorus : Stay with me\nFirst line of the song\nMastering : Someone");
});

test("credits NetEase closes with are left out once two of them end the song", async () => {
  const lyric = "[00:10.00] First line of the song\n[00:20.00] Male : Stay with me\n[00:40.00] Guitar : Player One\n[00:40.50] Recorded at Some Studio\n[00:41.00] Bass : Player Two";
  const closed = found(await find(AFRICA, netEaseLyric(lyric)));
  assert.equal(closed.words, "First line of the song\nMale : Stay with me");
});

test("a closing credit needs no space before its colon, and a time is still sung", async () => {
  const dropped = found(await find(AFRICA, netEaseLyric("[00:10.00] First line of the song\n[00:40.00] 贝斯：Player One\n[00:41.00] 鼓:Player Two")));
  assert.equal(dropped.words, "First line of the song");
  const one = found(await find(AFRICA, netEaseLyric("[00:10.00] First line of the song\n[00:40.00] 贝斯：Player One")));
  assert.equal(one.words, "First line of the song\n贝斯：Player One");
  const times = found(await find(AFRICA, netEaseLyric("[00:10.00] First line of the song\n[00:40.00] 7:30 in the night\n[00:41.00] When it's 11:30 in the night")));
  assert.equal(times.words, "First line of the song\n7:30 in the night\nWhen it's 11:30 in the night");
  // Punctuation isn't who played, and neither is a colon with no label.
  const marks = found(await find(AFRICA, netEaseLyric("[00:10.00] First line of the song\n[00:40.00] ???: still here\n[00:41.00] !!!: still here")));
  assert.equal(marks.words, "First line of the song\n???: still here\n!!!: still here");
  const blank = found(await find(AFRICA, netEaseLyric("[00:10.00] First line of the song\n[00:40.00]  : Someone\n[00:41.00]   : Else")));
  assert.equal(blank.words, "First line of the song\n: Someone\n: Else");
});

test("Letras's words come from the page its search points to, untimed and without its ads", async () => {
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, '{"result":{"songs":[]},"code":200}'],
    [LETRAS_SEARCH, fixture("letras-search.txt")],
    [LETRAS_PAGE, fixture("letras-song.html")],
  ]);
  const lyrics = found(await find({ title: "Gracias a la vida", artist: "Mercedes Sosa" }, net));
  assert.equal(lyrics.source, "letras");
  assert.deepEqual(lyrics.lines, []);
  assert.equal(lyrics.words, "Paper boats along the river\nWe sang until the morning's came\n\nEvery window holds a lantern\nAnd the night forgets its name");
});

test("Letras's page cut off in the middle of a tag leaves none of it in the words", async () => {
  const net = internet([
    [LRCLIB, "[]"],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, '{"result":{"songs":[]},"code":200}'],
    [LETRAS_SEARCH, fixture("letras-search.txt")],
    [LETRAS_PAGE, '<div class="lyric-original"><p>Paper boats<br/>Along the river<script src="x"</div>'],
  ]);
  const lyrics = found(await find({ title: "Gracias a la vida", artist: "Mercedes Sosa" }, net));
  assert.equal(lyrics.words, "Paper boats\nAlong the river");
});

test("untimed words give way to timed ones elsewhere, and are kept when there are none", async () => {
  const row = { trackName: "Africa", artistName: "Toto", plainLyrics: "Untimed words" };
  const timed = internet([
    [LRCLIB, JSON.stringify([row])],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, fixture("netease-search.json")],
    [NETEASE_LYRIC, fixture("netease-lyric.json")],
  ]);
  assert.equal(found(await find(AFRICA, timed)).source, "netease");
  // Letras's are untimed too, so they can't better them, and it isn't asked.
  const none = internet([[LRCLIB, JSON.stringify([row])], [YTM_SEARCH, "{}"], [NETEASE_SEARCH, '{"result":{"songs":[]},"code":200}']]);
  assert.equal(found(await find(AFRICA, none)).words, "Untimed words");
});

test("words timed for another take stay, when no one has them for this one", async () => {
  const net = internet([[LRCLIB, fixture("lrclib-search.json")], ...nothing.slice(1)]);
  const lyrics = found(await find({ ...AFRICA, lengthMs: 200_000 }, net));
  assert.equal(lyrics.source, "lrclib");
  assert.ok(lyrics.lines.length > 0);
});

test("a title with a tag is looked for again without it", async () => {
  const row = { trackName: "Africa", artistName: "Toto", plainLyrics: "The words" };
  const net = internet([
    [(/track_name=Africa&/), JSON.stringify([row])],
    [LRCLIB, "[]"],
    [YTM_SEARCH, "{}"],
    [NETEASE_SEARCH, '{"result":{"songs":[]},"code":200}'],
    [LETRAS_SEARCH, 'LetrasSug({"response":{"docs":[]}})'],
    ["https://genius.com/api/search/multi", '{"response":{"sections":[]}}'],
  ]);
  assert.equal(found(await find({ title: "Africa (Radio Session)", artist: "Toto" }, net)).words, "The words");
});

test("LRCLIB saying it's an instrumental is believed when no one has words", async () => {
  const net = internet([[LRCLIB, JSON.stringify([{ trackName: "Africa", artistName: "Toto", instrumental: true, plainLyrics: null, syncedLyrics: null }])], ...nothing.slice(1)]);
  assert.deepEqual(await find(AFRICA, net), { kind: "instrumental" });
});

test("LRCLIB busy is asked again, as it asks, and then answers", async () => {
  let tries = 0;
  const net = internet([[LRCLIB, () => (++tries < 3 ? { status: 429, text: "{}" } : fixture("lrclib-search.json"))]]);
  assert.equal(found(await find(AFRICA, net)).source, "lrclib");
  assert.equal(tries, 3);
});

test("no one reachable is not the same as no lyrics", async () => {
  const net = internet([[/./, "unreachable"]]);
  assert.deepEqual(await find(AFRICA, net), { kind: "unavailable" });
});

test("LRCLIB, which has most songs, busy all along while the others have none: it isn't known", async () => {
  const net = internet([[LRCLIB, { status: 503, text: "busy" }], ...nothing.slice(1)]);
  assert.deepEqual(await find(AFRICA, net), { kind: "unavailable" });
});

test("LRCLIB answers, and one other is down: the song has no lyrics", async () => {
  const net = internet([[LRCLIB, "[]"], [YTM_SEARCH, "unreachable"], ...nothing.slice(2)]);
  assert.deepEqual(await find(AFRICA, net), { kind: "none" });
});

test("timed lines: several stamps, an offset, and word stamps", () => {
  assert.deepEqual(parseLrc("[offset:+500]\n[00:01.50][00:03.00]Twice <00:03.20>over\n[01:02.5]Later\n[ti:Not a line]\n[00:02.000]\n[01:30.00]Words [in brackets] stay"), [
    { timeMs: 1_000, text: "Twice over" },
    { timeMs: 1_500, text: "" },
    { timeMs: 2_500, text: "Twice over" },
    { timeMs: 62_000, text: "Later" },
    { timeMs: 89_500, text: "Words [in brackets] stay" },
  ]);
});

test("Genius supplies untimed words when the other sites have none", async () => {
  const song = { title: "Paper Boats", artist: "River Band" };
  const search = { response: { sections: [{ hits: [{ type: "song", result: { title: song.title, artist_names: song.artist, path: "/River-band-paper-boats-lyrics" } }] }] } };
  const net = internet([
    ["https://genius.com/api/search/multi", JSON.stringify(search)],
    ...nothing,
    ["https://genius.com/River-band-paper-boats-lyrics", '<div data-lyrics-container="true">Paper Boats Lyrics<br>[Verse 1]<br>Paper boats<br><a>along</a> the river</div>'],
  ]);
  assert.deepEqual(await find(song, net), { kind: "found", words: "Paper boats\nalong the river", lines: [], source: "genius" });
});

test("Genius's language menu and page name are not words", async () => {
  const song = { title: "Paper Boats", artist: "River Band" };
  const search = { response: { sections: [{ hits: [{ type: "song", result: { title: song.title, artist_names: song.artist, path: "/River-band-paper-boats-lyrics" } }] }] } };
  const net = internet([
    ["https://genius.com/api/search/multi", JSON.stringify(search)],
    ...nothing,
    [
      "https://genius.com/River-band-paper-boats-lyrics",
      '<div data-lyrics-container="true"><div data-exclude-from-selection="true" class="Header"><div><button><span>Translations</span></button><span>Romanization</span></div><h2>Paper Boats Lyrics</h2></div>[Note]<br>[Verse 1]<br>Paper boats<div data-exclude-from-selection="true"></div><br>along the river</div>',
    ],
  ]);
  assert.deepEqual(await find(song, net), { kind: "found", words: "Paper boats\nalong the river", lines: [], source: "genius" });
});

test("Genius rejects other artists, versions and paths outside its site", async () => {
  const hit = (title: string, artist: string, path: string) => ({ type: "song", result: { title, artist_names: artist, path } });
  const search = { response: { sections: [{ hits: [hit("Paper Boats", "Another Band", "/wrong"), hit("Paper Boats (Live)", "River Band", "/live"), hit("Paper Boats", "River Band", "//elsewhere.invalid/")] }] } };
  const net = internet([["https://genius.com/api/search/multi", JSON.stringify(search)], ...nothing]);
  assert.deepEqual(await find({ title: "Paper Boats", artist: "River Band" }, net), { kind: "none" });
  assert.ok(!net.asked.some((url) => url.includes("elsewhere.invalid")));
});

test("Genius joins nested boxes, decodes entities, and removes verse headings", async () => {
  const hit = { type: "song", result: { title: "Paper Boats", artist_names: "River Band", path: "/paper-boats" } };
  const net = internet([
    ["https://genius.com/api/search/multi", JSON.stringify({ response: { sections: [{ hits: [hit] }] } })],
    ["https://genius.com/paper-boats", '<div data-lyrics-container="true">Paper Boats Lyrics<br>[Verse]<br>River &amp; rain<div>flow</div></div><div>Footer</div><div data-lyrics-container="true">Home<br>[Outro]</div>'],
    ...nothing,
  ]);
  assert.equal(found(await find({ title: "Paper Boats", artist: "River Band" }, net)).words, "River & rainflow\nHome");
});

test("Genius can mark a song instrumental and handles a failed page", async () => {
  const hit = (instrumental: boolean) => ({ type: "song", result: { title: "Paper Boats", artist_names: "River Band", path: "/paper-boats", instrumental } });
  const net = (instrumental: boolean) => internet([
    ["https://genius.com/api/search/multi", JSON.stringify({ response: { sections: [{ hits: [hit(instrumental)] }] } })],
    ["https://genius.com/paper-boats", { status: 403 }], ...nothing,
  ]);
  const song = { title: "Paper Boats", artist: "River Band" };
  assert.deepEqual(await find(song, net(true)), { kind: "instrumental" });
  assert.deepEqual(await find(song, net(false)), { kind: "none" });
});

test("a Genius result cannot redirect the request through a backslash path", async () => {
  const hit = { type: "song", result: { title: "Paper Boats", artist_names: "River Band", path: "/\\elsewhere.invalid/" } };
  const net = internet([["https://genius.com/api/search/multi", JSON.stringify({ response: { sections: [{ hits: [hit] }] } })], ...nothing]);
  assert.deepEqual(await find({ title: "Paper Boats", artist: "River Band" }, net), { kind: "none" });
  assert.equal(net.asked.length, 5);
});

test("Genius's title in the song's own script is matched by the Latin name after it", async () => {
  const page = '<div data-lyrics-container="true">Paper Boats Lyrics<br>Paper boats along the river</div>';
  const hit = (title: string, artist: string, path: string) => ({ type: "song", result: { title, artist_names: artist, path } });
  const asked = (hits: unknown[]) => internet([
    ["https://genius.com/api/search/multi", JSON.stringify({ response: { sections: [{ hits }] } })],
    ["https://genius.com/paper", page], ["https://genius.com/other", page], ...nothing,
  ]);
  const song = { title: "Paper Boats", artist: "River Band" };
  const credited = "강물 (River Band)";
  // The same name, and the same name with a letter misspelled, as Genius spells it.
  assert.equal(found(await find(song, asked([hit("종이배 (Paper Boats)", credited, "/paper")]))).source, "genius");
  assert.equal(found(await find(song, asked([hit("종이배 (Paper Boots)", credited, "/paper")]))).source, "genius");
  const none = async (hits: unknown[]) => assert.deepEqual(await find(song, asked(hits)), { kind: "none" });
  // Two letters off, or the artist is someone else's, or the title is in Latin letters already.
  await none([hit("종이배 (Paper Boxes)", credited, "/paper")]);
  await none([hit("종이배 (Paper Boots)", "Another Band", "/paper")]);
  await none([hit("Paper Boots (Remix)", credited, "/paper")]);
  // Another version, whatever the script.
  await none([hit("종이배 Live (Paper Boots)", credited, "/paper")]);
  // Two different songs can't both be it.
  await none([hit("종이배 (Paper Boots)", credited, "/paper"), hit("종이배 둘 (Paper Boats)", credited, "/other")]);
  // A title short enough that one letter makes another word is matched only as written.
  const short = { title: "Boat", artist: "River Band" };
  assert.deepEqual(await find(short, asked([hit("배 (Boot)", credited, "/paper")])), { kind: "none" });
  assert.equal(found(await find(short, asked([hit("배 (Boat)", credited, "/paper")]))).source, "genius");
  // A title with letters other than a to z can't be told apart one letter at a time.
  assert.deepEqual(await find({ title: "Paper Boats 舟", artist: "River Band" }, asked([hit("종이배 (Paper Boats 舟)", credited, "/paper")])), { kind: "none" });
});

test("a live or remix album identifies the take even when the track title does not", async () => {
  for (const albumName of ["Live", "Remix"]) {
    const net = internet([
      [LRCLIB, (url) => new URL(url).searchParams.get("artist_name") === "Band" ? JSON.stringify([
        { trackName: "Love Song", artistName: "Band", albumName, duration: 267, syncedLyrics: "[00:10.00] Another take" },
      ]) : "[]"],
      ...nothing.slice(1),
    ]);
    assert.deepEqual(await find({ title: "Love Song", artist: "Band feat. Guest", lengthMs: 267_000 }, net), { kind: "none" });
  }
});

test("the artist Live cannot turn its live recording into a studio song on a bare-title retry", async () => {
  const net = internet([
    [LRCLIB, (url) => new URL(url).searchParams.get("artist_name") === "Live" ? JSON.stringify([
      { trackName: "Love Song", artistName: "Live", duration: 267, syncedLyrics: "[00:10.00] Studio take" },
    ]) : "[]"],
    ...nothing.slice(1),
  ]);
  assert.deepEqual(await find({ title: "Love Song (Live)", artist: "Live feat. Guest", lengthMs: 267_000 }, net), { kind: "none" });
});

test("the lead artist must name the same take even when it lasts just as long", async () => {
  const artist = "Band feat. Guest";
  const timed = (trackName: string, albumName = "") => ({ trackName, artistName: "Band", albumName, duration: 267, syncedLyrics: `[00:10.00] ${trackName}` });
  async function ask(title: string, ...copies: ReturnType<typeof timed>[]) {
    const full = { trackName: title, artistName: artist, plainLyrics: "Plain full credit", duration: 267 };
    const net = internet([
      [LRCLIB, (url) => JSON.stringify(new URL(url).searchParams.get("artist_name") === artist ? [full] : copies)],
      ...nothing.slice(1),
    ]);
    return found(await find({ title, artist, lengthMs: 267_000 }, net)).words;
  }
  for (const title of ["Love Song (Live)", "Love Song - Remix"]) {
    assert.equal(await ask("Love Song", timed(title)), "Plain full credit");
    assert.equal(await ask(title, timed("Love Song")), "Plain full credit");
    assert.equal(await ask(title, timed(title)), title);
    const net = internet([
      [LRCLIB, (url) => new URL(url).searchParams.get("artist_name") === artist ? "[]" : JSON.stringify([timed("Love Song")])],
      ...nothing.slice(1),
    ]);
    assert.deepEqual(await find({ title, artist }, net), { kind: "none" });
  }
  assert.equal(await ask("Love Song (Remix)", timed("Love Song (Live Remix)")), "Plain full credit");
  assert.equal(await ask("Love Song (Remix)", timed("Love Song (Live)"), timed("Love Song", "Remix")), "Love Song");
  for (const [take, album] of [
    ["Live", "En Vivo"],
    ["En Vivo", "Live"],
    ["Ao Vivo", "En Directo"],
    ["En Vivo 2012 Remaster", "Live"],
    ["Acoustic", "Hits (Acústico)"],
    ["Acústico", "Hits (Acoustic)"],
    ["Acústica", "Hits (Acoustic)"],
    ["Karaoke", "Hits (Karaoke)"],
    ["Instrumental", "Hits (Instrumental)"],
    ["Demo", "Hits (Demo)"],
  ] as const) {
    const title = `Love Song (${take})`;
    assert.equal(await ask(title, timed(title, album)), title);
  }
  assert.equal(await ask("Love Song", timed("Love Song", "Live Forever")), "Love Song");
  assert.equal(await ask("Love Song", timed("Love Song", "Acoustic Forever")), "Love Song");
  for (const album of [
    "Live!", "(Live)", "Concert (Live)", "Concert (Live at Wembley)", "Concert (Live) (Remastered)", "Concert (Live) - 24-bit Remaster",
    "Love Song (Remix) - Single", "Live at Wembley", "Live (Remastered)", "Unplugged",
    "Acoustic", "Acústico", "Acústica", "Karaoke", "Instrumental", "Demo",
    "Hits (Acoustic)", "Hits (Acústico)", "Hits (Acústica)", "Hits (Karaoke)", "Hits (Instrumental)", "Hits (Demo)",
  ]) {
    assert.equal(await ask("Love Song", timed("Love Song", album)), "Plain full credit", album);
  }
  assert.equal(await ask("Live Forever", timed("Live Forever", "En Vivo")), "Plain full credit");
  assert.equal(await ask("Love Song (Live)", timed("Love Song (Live)", "Concert (Live Remix)")), "Plain full credit");
  for (const label of ["Original Mix", "Album Mix", "Radio Mix"]) {
    const title = `Love Song (${label})`;
    assert.equal(await ask("Love Song", timed(title)), title);
  }
  assert.equal(await ask("Love Song", timed("Love Song (Remastered)")), "Love Song (Remastered)");
});

test("LRCLIB falls back to the lead artist for multi-artist credits without weakening checks", async () => {
  const credit = "Nonpalidece, Fito Páez, Fabiana Cantilo & Dean Fraser";
  const song: Song = { title: "Love Song", artist: credit, lengthMs: 267_000 };
  const shortTake = { trackName: "Love Song", artistName: "Nonpalidece", duration: 238, syncedLyrics: "[00:05.00] Short take" };
  const rightTake = { trackName: "Love Song", artistName: "Nonpalidece", duration: 266, syncedLyrics: "[00:10.00] Escucha bien" };
  const net = internet([
    [LRCLIB, (url) => {
      const artist = new URL(url).searchParams.get("artist_name");
      if (artist === credit) return "[]";
      if (artist === "Nonpalidece") return JSON.stringify([shortTake, rightTake]);
      return "[]";
    }],
    ...nothing.slice(1),
  ]);
  const lyrics = found(await find(song, net));
  assert.equal(lyrics.source, "lrclib");
  assert.equal(lyrics.lengthMs, 266_000);
  assert.deepEqual(lyrics.lines, [{ timeMs: 10_000, text: "Escucha bien" }]);
  assert.deepEqual(net.asked.map((url) => new URL(url).searchParams.get("artist_name")), [credit, "Nonpalidece"]);

  // Full-artist untimed match is upgraded by a timed fitting lead-artist copy, and kept when lead-artist has none.
  const fullPlain = { trackName: "Love Song", artistName: credit, plainLyrics: "Plain full credit" };
  const upgradedNet = internet([
    [LRCLIB, (url) => JSON.stringify([new URL(url).searchParams.get("artist_name") === credit ? fullPlain : rightTake])],
    ...nothing.slice(1),
  ]);
  assert.equal(found(await find(song, upgradedNet)).words, "Escucha bien");

  const keptNet = internet([
    [LRCLIB, (url) => (new URL(url).searchParams.get("artist_name") === credit ? JSON.stringify([fullPlain]) : "[]")],
    ...nothing.slice(1),
  ]);
  assert.equal(found(await find(song, keptNet)).words, "Plain full credit");

  // Failure on first call returns unavailable without querying the lead artist.
  const failedFirst = internet([[LRCLIB, { status: 503 }], ...nothing.slice(1)]);
  assert.deepEqual(await find(song, failedFirst), { kind: "unavailable" });
  assert.ok(failedFirst.asked.filter((url) => url.startsWith(LRCLIB)).every((url) => new URL(url).searchParams.get("artist_name") === credit));

  // Empty full credit + failed lead artist returns unavailable rather than none.
  const failedLead = internet([
    [LRCLIB, (url) => (new URL(url).searchParams.get("artist_name") === credit ? "[]" : { status: 503 })],
    ...nothing.slice(1),
  ]);
  assert.deepEqual(await find(song, failedLead), { kind: "unavailable" });

  // Single-artist credit makes only one LRCLIB request.
  const single = internet([...nothing]);
  assert.deepEqual(await find({ title: "Love Song", artist: "  Nonpalidece  ", lengthMs: 267_000 }, single), { kind: "none" });
  assert.equal(single.asked.filter((url) => url.startsWith(LRCLIB)).length, 1);

  // Full-artist well-timed fitting match short-circuits without querying the lead artist.
  const fullTimed = { trackName: "Love Song", artistName: credit, duration: 266, syncedLyrics: "[00:10.00] Full credit timed" };
  const fullTimedNet = internet([
    [LRCLIB, (url) => (new URL(url).searchParams.get("artist_name") === credit ? JSON.stringify([fullTimed]) : JSON.stringify([rightTake]))],
    ...nothing.slice(1),
  ]);
  assert.equal(found(await find(song, fullTimedNet)).words, "Full credit timed");
  assert.deepEqual(fullTimedNet.asked.filter((url) => url.startsWith(LRCLIB)).map((url) => new URL(url).searchParams.get("artist_name")), [credit]);

  // Full-artist instrumental short-circuits without querying the lead artist.
  const fullInstrumental = { trackName: "Love Song", artistName: credit, instrumental: true };
  const fullInstNet = internet([
    [LRCLIB, (url) => (new URL(url).searchParams.get("artist_name") === credit ? JSON.stringify([fullInstrumental]) : JSON.stringify([rightTake]))],
    ...nothing.slice(1),
  ]);
  assert.deepEqual(await find(song, fullInstNet), { kind: "instrumental" });
  assert.deepEqual(fullInstNet.asked.filter((url) => url.startsWith(LRCLIB)).map((url) => new URL(url).searchParams.get("artist_name")), [credit]);

  // Other-take full-artist match upgrades when lead-artist has matching duration, and stays when lead-artist has no duration.
  const fullOtherTake = { trackName: "Love Song", artistName: credit, duration: 238, syncedLyrics: "[00:05.00] Full other take" };
  const leadTimedNoLength = { trackName: "Love Song", artistName: "Nonpalidece", syncedLyrics: "[00:10.00] Timed no length" };
  const upgradedOtherNet = internet([
    [LRCLIB, (url) => JSON.stringify([new URL(url).searchParams.get("artist_name") === credit ? fullOtherTake : rightTake])],
    ...nothing.slice(1),
  ]);
  assert.equal(found(await find(song, upgradedOtherNet)).words, "Escucha bien");

  const keptOtherNoLengthNet = internet([
    [LRCLIB, (url) => JSON.stringify([new URL(url).searchParams.get("artist_name") === credit ? fullOtherTake : leadTimedNoLength])],
    ...nothing.slice(1),
  ]);
  assert.equal(found(await find(song, keptOtherNoLengthNet)).words, "Full other take");

  // Wrong-artist result returned under the lead-artist query is rejected.
  const wrongArtist = { trackName: "Love Song", artistName: "Sara Bareilles", duration: 267, syncedLyrics: "[00:10.00] Wrong artist" };
  const wrongArtistNet = internet([
    [LRCLIB, (url) => (new URL(url).searchParams.get("artist_name") === credit ? "[]" : JSON.stringify([wrongArtist]))],
    ...nothing.slice(1),
  ]);
  assert.deepEqual(await find(song, wrongArtistNet), { kind: "none" });
});

test("leadArtist extracts the first artist only when the credit names more than one", () => {
  assert.equal(leadArtist("Nonpalidece, Fito Páez, Fabiana Cantilo & Dean Fraser"), "Nonpalidece");
  assert.equal(leadArtist("Lil Nas X feat. Billy Ray Cyrus"), "Lil Nas X");
  assert.equal(leadArtist("Lil Nas X & Billy Ray Cyrus"), "Lil Nas X");
  assert.equal(leadArtist("Static-X & Band"), "Static-X");
  assert.equal(leadArtist("&TEAM & Band"), "&TEAM");
  assert.equal(leadArtist("Band feat. Guest"), "Band");
  assert.equal(leadArtist("Band (feat. Guest)"), "Band");
  assert.equal(leadArtist("Band（feat. Guest）"), "Band");
  assert.equal(leadArtist("Band［feat. Guest］"), "Band");
  assert.equal(leadArtist("Artist A with Artist B"), "Artist A");
  assert.equal(leadArtist("Zion y Lennox"), "Zion");
  assert.equal(leadArtist("A，B"), "A");
  assert.equal(leadArtist("A ＆ B"), "A");
  assert.equal(leadArtist("A、B"), "A");
  assert.equal(leadArtist("A；B"), "A");
  assert.equal(leadArtist("A ＋ B"), "A");
  assert.equal(leadArtist("A ／ B"), "A");

  for (const single of [
    "X JAPAN",
    "X Ambassadors",
    "  with Corvo",
    "&TEAM",
    "Lil Nas X",
    "Static-X",
    "Generation X",
    "Corvo with ",
    "Band feat.",
    "Band feat. ",
    "Band (feat.)",
    "feat. Guest",
    "feat. Guest & Band",
    "(feat. Guest)",
    "!!! & Band",
    "Band & !!!",
    "Band & ",
    "Nonpalidece",
    "  Nonpalidece  ",
    "",
    "&",
  ]) {
    assert.equal(leadArtist(single), undefined, single);
  }
});

test("a guest credit only proves the guest's whole name", async () => {
  for (const credit of ["Fake Duo feat. Corvo Lantern", "Fake Duo (with Corvo Lantern)", "Fake Duo ｗｉｔｈ Corvo Lantern",
    "Fake Duo×Corvo Lantern", "Fake Duo v. Corvo Lantern", "Fake Duo [con Corvo Lantern]", "Fake Duo (vs. Corvo Lantern)"]) {
    const song = { title: "Song", artist: credit };
    const lyrics = (artistName: string) => find(song, internet([[LRCLIB, JSON.stringify([{ trackName: song.title, artistName, plainLyrics: "Words" }])], ...nothing]));
    assert.deepEqual(await lyrics("Corvo"), { kind: "none" }, credit);
    assert.equal(found(await lyrics("Corvo Lantern")).words, "Words");
    assert.equal(leadArtist(credit), "Fake Duo", credit);
  }
  assert.equal(artistInside("Corvo", "Corvo V. Lantern"), true);
  assert.equal(artistInside("Fake Duo (with Strings)", "Fake Duo (with Strings)"), true);
  assert.equal(artistInside("DC", "AC/DC"), false);
  assert.equal(artistInside("Garfunkel", "Simon & Garfunkel"), false);
  assert.equal(artistInside("Guest", "AC/DC feat. Guest"), true);
  assert.equal(artistInside("Bea", "Ann/Bea"), true);
  assert.equal(leadArtist("Corvo V. Lantern"), undefined);
  assert.equal(leadArtist("AC/DC"), undefined);
  assert.equal(leadArtist("Simon & Garfunkel feat. Corvo"), "Simon & Garfunkel");
});

test("a leading sign or X belongs to the first name", () => {
  assert.deepEqual(artistNames("&TEAM, Other"), ["&TEAM", "Other"]);
  assert.deepEqual(artistNames("X JAPAN"), ["X JAPAN"]);
  assert.deepEqual(artistNames("feat. Guest"), ["Guest"]);
  assert.deepEqual(artistNames("&"), []);
  assert.deepEqual(artistNames(" &  "), []);
  assert.deepEqual(artistNames("A feat"), ["A"]);
  assert.deepEqual(artistNames(" A , B featuring C ft D feat.E "), ["A", "B", "C", "D", "E"]);
  assert.equal(leadArtist("×Corvo with Lantern"), "×Corvo");
  assert.equal(leadArtist(",Band & Guest"), ",Band");
  assert.equal(leadArtist("Band (UK) with Other"), "Band (UK)");
  assert.equal(leadArtist("Band ( with Guest)"), "Band");
  assert.equal(leadArtist("  feat. Guest & Other"), undefined);
  assert.equal(leadArtist("Duo×Corvo Lantern"), "Duo");
  assert.equal(leadArtist("The AC/DC"), undefined);
  assert.equal(artistInside("DC", "  AC/DC feat. Guest"), false);
  assert.equal(artistInside("Lead & Guest", "Guest"), true);
  assert.deepEqual(artistNames("A+B/C"), ["A", "B", "C"]);
});

test("partial names identify a lead in either direction, never a later name", () => {
  for (const join of ["with", "ｗｉｔｈ", "WITH", "VS", "vs.", "ｖｓ．", "versus", "con", "v.", "×", "x", "y", "and", "und", "et"]) {
    const credit = `Fake Duo ${join} Corvo Lantern`;
    assert.equal(artistInside(credit, "Corvo"), false, credit);
    assert.equal(artistInside("Corvo", credit), false, credit);
    assert.equal(artistInside("Corvo Lantern", credit), true, credit);
    assert.equal(artistInside("Fake Duo Orchestra", credit), true, credit);
  }
  assert.equal(artistInside("Corvo", "With Corvo Lantern"), true);
  assert.equal(artistInside("Corvo", "Band Withers Corvo Lantern"), true);
  assert.equal(artistInside("Corvo", "Band-with Corvo Lantern"), true);
  assert.equal(artistInside("Corvo", "Band VS.Corvo Lantern"), true);
  assert.equal(artistInside("Corv", "Corvo Lantern"), false);
  assert.equal(artistInside("Corvo Lantern", "Corv"), false);
  assert.equal(artistInside("Corvo Lantern", "Corvo"), true);
  assert.equal(artistInside("Corvo", "!!!"), true);
  assert.equal(artistInside("!!!", "Corvo"), false);
  assert.equal(artistInside("The ＡＣ／ＤＣ", "AC/DC"), true);
  assert.equal(artistInside("Simon & Garfunkel", "Simon"), false);
  assert.equal(artistInside("Guest", "Simon ＆ Garfunkel feat. The Guest"), true);
  assert.equal(artistInside("Linus", "Lena&Linus"), true);
  assert.equal(artistInside("名", "名／別"), true);
  assert.equal(artistInside("Kane", "Kane and Gabe"), true);
  assert.equal(artistInside("Voice", "Fake Duo (with The Voice)"), true);
});

test("a guest or a co-artist can be a band with its own separator", async () => {
  for (const [band, part] of [["AC/DC", "DC"], ["Simon & Garfunkel", "Simon"]] as const) {
    for (const artist of [band + " [with Guest]", "Fake Duo feat. " + band, "Guest & " + band, band + " / Guest", "Guest (feat. " + band + ")"]) {
      assert.equal(artistInside(part, artist), false, artist);
      assert.equal(artistInside(artist, part), false, artist);
      assert.equal(artistInside(band, artist), true, artist);
    }
    assert.equal(leadArtist(band + " [with Guest]"), band);
    assert.equal(leadArtist(band + " / Guest"), band);
    assert.equal(leadArtist("Fake Duo feat. " + band), "Fake Duo");
  }
  const net = internet(nothing);
  await find({ title: "Song", artist: "AC/DC [with Guest]" }, net);
  assert.deepEqual(net.asked.filter((url) => url.startsWith(LRCLIB)).map((url) => new URL(url).searchParams.get("artist_name")),
    ["AC/DC [with Guest]", "AC/DC"]);
  assert.deepEqual(artistNames("AC/DC & Simon & Garfunkel"), ["AC/DC", "Simon & Garfunkel"]);
  assert.deepEqual(artistNames("A/CDC"), ["A", "CDC"]);
  assert.equal(artistInside("Guest", "AC/DC [with Guest]"), true);
  assert.equal(artistInside("Y", "X/Y"), true);
});

test("a punctuation-only lead does not make the next artist a lead", async () => {
  const song = { title: "Song", artist: "!!!, Corvo Lantern" };
  const lyrics = (artistName: string) => find(song, internet([[LRCLIB, JSON.stringify([{ trackName: song.title, artistName, plainLyrics: "Words" }])], ...nothing]));
  assert.deepEqual(await lyrics("Corvo"), { kind: "none" });
  assert.equal(found(await lyrics("Corvo Lantern")).words, "Words");
  assert.equal(artistInside(song.artist, "Corvo"), false);
});

test("artist matching parity covers guest-only credits, leading commas, guestless wholes, and brackets", () => {
  // Guest-only credits never count as a lead for partial matching, while exact guest matches still hold.
  assert.equal(artistInside("Corvo", "feat. Corvo Lantern"), false);
  assert.equal(artistInside("feat. Corvo Lantern", "Corvo"), false);
  assert.equal(artistInside("Corvo", "(feat. Corvo Lantern)"), false);
  assert.equal(artistInside("Corvo", "feat. Corvo"), true);
  assert.equal(artistInside("Corvo", "(feat. Corvo)"), true);

  // Leading commas do not stop joiner splitting.
  assert.equal(leadArtist(", Band with Guest"), ", Band");
  assert.equal(artistInside("Lantern", ", Fake Band with Lantern Club"), false);

  // Guest-stripped whole credits still match the same credit written differently.
  assert.equal(artistInside("Al & Bo feat. Q", "Al-Bo"), true);
  assert.equal(artistInside("Al-Bo", "Al & Bo feat. Q"), true);
  assert.equal(artistInside("Al & Bobby", "Al-Bobby Band"), true);

  // CJK version brackets split joiners, and conjunctions inside brackets stay unsplit in listed().
  assert.equal(artistInside("Corvo", "Fake Duo【with Corvo Lantern】"), false);
  assert.equal(artistInside("Corvo", "Fake Duo〔with Corvo Lantern〕"), false);
  assert.equal(artistInside("Corvo Lantern", "Fake Duo【with Corvo Lantern】"), true);
  assert.equal(leadArtist("Fake Duo【with Corvo Lantern】"), "Fake Duo");
  assert.equal(leadArtist("AC/DC【with Guest】"), "AC/DC");
  assert.equal(artistInside("Corvo", "Band (and Corvo)"), false);
});

test("the credit without a guest can match a whole name in either list", () => {
  const band = "Blur (feat. One) Sun";
  const list = "Blur Sun, Guest";
  assert.equal(artistInside(list, band), true);
  assert.equal(artistInside(band, list), true);
  assert.equal(artistInside("(feat. Jane) feat. Sam", "Other"), false);
  assert.equal(artistInside("Lead feat. Guest", "Other"), false);
});

test("a join at the start of a name or a middle initial does not introduce a guest", () => {
  assert.equal(artistInside("  With Ann", "Ann"), false);
  assert.equal(artistInside("  V. Ann", "Ann"), false);
  assert.equal(artistInside("Ann V. Bea", "Ann"), false);
  assert.equal(artistInside("Ann V. Bea", "Bea"), false);
  assert.equal(artistInside("Ann v. Bea", "Bea"), true);
  assert.equal(artistInside("Songbird feat. Ann", "Ann / Bea"), true);
  assert.equal(wholeArtist("(feat. Ann)"), "featann");
  assert.equal(bandName("The AC/DC (feat. Bea)"), "The AC/DC");
  for (const name of ["Simon&Garfunkel", "Simon  & Garfunkel", "Simon &Garfunkel"]) {
    assert.deepEqual(artistNames(name), [name]);
  }
});

test("a punctuation-only lead cannot turn the following credit into a partial lead", () => {
  for (const guest of ["!!!, Lantern", "feat. Lantern", "(feat. Lantern)", "(feat. Jo) feat. Lantern"]) {
    assert.equal(artistInside("Lantern Band", guest), false, guest);
    assert.equal(artistInside(guest, "Lantern Band"), false, guest);
  }
  assert.equal(artistInside("feat. Lantern", "(feat. Al) feat. Alpha (feat. Beta)"), false);
});

test("the article and guest can appear on either side of a band comparison", () => {
  for (const [left, right] of [
    ["(feat. Jo) Lantern", "feat. Lantern"],
    ["The Lantern & Stone ft. Jane", "Lantern Band"],
    ["The Lantern & Stone ft. Jane", "The LanternStone Band"],
    ["The Alpha / Beta", "(feat. Jane) Alpha Co."],
  ] as const) {
    assert.equal(artistInside(left, right), true, left);
    assert.equal(artistInside(right, left), true, right);
  }
  assert.equal(leadArtist("Alpha ( feat. Guest)"), "Alpha");
  assert.equal(leadArtist("Alpha (US)(feat. Guest)"), "Alpha (US)");
  assert.equal(leadArtist("Alpha (feat. Guest"), undefined);
});

test("the artist list keeps literal names unless the credit includes a protected band", () => {
  assert.deepEqual([...artists("Corvo with Lantern")], ["corvowithlantern"]);
  assert.deepEqual([...artists("AC/DC with Lantern")], ["acdc", "lantern", "acdcwithlantern"]);
  // Feat belongs to this band's name. Only the bracketed artist is the guest.
  assert.equal(creditsArtist("Little Feat (feat. Ann)", "littlefeat"), true);
  assert.equal(creditsArtist("Corvo feat. AC/DC", "acdc"), true);
  assert.equal(creditsArtist("Corvo feat. AC/DC", "dc"), false);
  assert.equal(artistInside("The Al & Bo feat. Q", "AlBo feat. V"), true);
  assert.equal(artistInside("AlBo feat. V", "The Al & Bo feat. Q"), true);
  assert.equal(artistInside("The Al & Bo feat. Q", "Al & Bo feat. V"), true);
});

test("two guest-only credits do not identify the same lead", () => {
  assert.equal(artistInside("feat. Alpha", "feat. Beta"), false);
  assert.equal(artistInside("(ft. Ann) feat. Alpha", "(ft. Bo) feat. Beta"), false);
  assert.equal(artistInside("featuring (ft. Ann)", "Featuring Band"), false);
  assert.equal(artistInside(" featuring (ft. Ann)", "Featuring"), false);
  assert.equal(artistInside("Al & Bo feat. Q", "(feat. Ann) Al Bo"), true);
  assert.equal(artistInside("The Al & Bo feat. Q", "AlBo"), true);
  assert.equal(artistInside("AlBo", "The Al & Bo feat. Q"), true);
});

test("LRCLIB skips unusable timing and keeps the first tied timed copy with its offset", async () => {
  const song = { trackName: "Africa", artistName: "Toto" };
  const rows = [
    { ...song, duration: 295, syncedLyrics: "[00:01.00]♪", plainLyrics: "Plain", instrumental: true },
    { ...song, duration: 294, syncedLyrics: "[offset:+500]\n[00:02.00]First" },
    { ...song, duration: 296, syncedLyrics: "[00:01.00]Second" },
  ];
  const lyrics = found(await find(AFRICA, internet([[LRCLIB, JSON.stringify(rows)]])));
  assert.equal(lyrics.lengthMs, 294_000);
  assert.equal(lyrics.words, "First");
  assert.deepEqual(lyrics.lines, [{ timeMs: 1_500, text: "First" }]);
});
