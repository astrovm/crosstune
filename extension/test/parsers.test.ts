import assert from "node:assert/strict";
import { test } from "node:test";
import { appleMusic, deezer, musicVideo, soundCloud, spotify, spotifyAlbum, tidal, youtube } from "../src/parsers.ts";
import { embedOf, fixture } from "./support.ts";

test("a Spotify embed page names the song, its artist and its length", () => {
  assert.deepEqual(spotify(fixture("spotify-embed-track.html"), "track"), { title: "Never Gonna Give You Up", artist: "Rick Astley", type: "track", lengthMs: 213_573 });
});

test("a track page names Spotify's album, while the embed and music video do not identify a song release", () => {
  const album = (description: string) => spotifyAlbum(`<meta property="og:description" content="${description}"/>`);
  assert.equal(album("Tame Impala · Deadbeat · Song · 2025"), "Deadbeat");
  assert.equal(album("Band ·  Hits &amp; More  · Song · 2025"), "Hits & More");
  assert.equal(album("Ella Langley · Be Her · Music video · 2026"), "");
  assert.equal(album("Band · Song · 2025"), "");
  assert.equal(spotifyAlbum(fixture("spotify-embed-track.html")), "");
});

test("a Spotify album's embed page names its artist under its name", () => {
  // No song of Discovery's is explicit, so it's a clean album.
  assert.deepEqual(spotify(fixture("spotify-embed-album.html"), "album"), { title: "Discovery", artist: "Daft Punk", type: "album", explicit: false });
});

test("a Spotify artist's or playlist's embed page is only its name", () => {
  assert.deepEqual(spotify(fixture("spotify-embed-artist.html"), "artist"), { title: "Rick Astley", artist: "", type: "artist" });
  assert.deepEqual(spotify(fixture("spotify-embed-playlist.html"), "playlist"), { title: "Today’s Top Hits", artist: "", type: "playlist" });
});

test("a song by several artists names them all, and a broken embed page is nothing", () => {
  assert.deepEqual(spotify(embedOf({ name: "Song", artists: [{ name: "A" }, { name: " " }, { name: "B" }] }), "track"), { title: "Song", artist: "A, B", type: "track" });
  assert.deepEqual(spotify(embedOf({ name: "Playlist", duration: 200_000 }), "playlist"), { title: "Playlist", artist: "", type: "playlist" });
  assert.equal(spotify(`<script id="__NEXT_DATA__">{not json</script>`, "track"), null);
  assert.equal(spotify(embedOf({ name: " " }), "track"), null);
});

test("a page with nothing to read is no metadata", () => {
  assert.equal(spotify("<html></html>", "track"), null);
  assert.equal(tidal("<html></html>", "track"), null);
});

test("the artist still has a dash when the song ends with a remaster", () => {
  for (const dash of [" - ", " – ", " — "]) {
    const title = "Song" + dash + "Remastered 2011";
    const song = { title, artist: "Band", type: "track" };
    assert.deepEqual(youtube({ title, author_name: "Band" }), song);
    assert.deepEqual(youtube({ title: "Band" + dash + title, author_name: "Label" }), song);
    assert.deepEqual(musicVideo("Band" + dash + "Song (2011 Remaster)", "Label"), { ...song, title: "Song (2011 Remaster)" });
  }
});

test("a dash inside a recording note does not name the artist", () => {
  for (const title of ["Song （Live - 2011）", "Song ［Take – 2］", "Song 〔Acoustic — 2008〕", "Song 【Live- 2011】", "Song (Live- 2011)"]) {
    assert.deepEqual(youtube({ title, author_name: "Band" }), { title, artist: "Band", type: "track" });
    assert.equal(musicVideo(title, "Band"), null);
  }
  for (const artist of ["Band 【Mail - New】", "Band 【Mix [Acoustic - 2010] – May】"]) {
    assert.deepEqual(musicVideo(artist + " - Song", "Label"), { title: "Song", artist, type: "track" });
  }
  assert.deepEqual(youtube({ title: "Band- Song 【Live- 2020】", author_name: "Label" }),
    { title: "Song 【Live- 2020】", artist: "Band", type: "track" });
  assert.deepEqual(youtube({ title: "Band - 【HD】Song", author_name: "Label" }),
    { title: "【HD】Song", artist: "Band", type: "track" });
  assert.deepEqual(youtube({ title: "Band- Song- Again", author_name: "Label" }),
    { title: "Band- Song- Again", artist: "Label", type: "track" });
  assert.deepEqual(youtube({ title: "Artist- Song", author_name: "Band - Topic" }),
    { title: "Artist- Song", artist: "Band", type: "track" });
  assert.equal(musicVideo("Band- Song", "Label"), null);
  assert.equal(musicVideo("Concert 【公式】", "Label"), null);
  assert.equal(musicVideo("Concert (公式)", "Label")?.title, "Concert");
});

test("a musical symbol before nested brackets leaves the artist separator in place", () => {
  const artist = "𝄞 Band 【Mix （A - B） – C】";
  const title = "Song 【Live - 2024】";
  assert.deepEqual(musicVideo(`${artist} - ${title}`, "Label"), { title, artist, type: "track" });
});

test("a dash typed right after the artist splits however the song is spaced or quoted", () => {
  const song = { title: "Song", artist: "Band 182", type: "track" };
  // The artist can end in a number, and the song can follow more than one space.
  assert.deepEqual(youtube({ title: "Band 182- Song", author_name: "Label" }), song);
  assert.deepEqual(youtube({ title: "Band 182-  Song", author_name: "Label" }), song);
  // The song is read without the space after the dash, so its quotes and track number still come off.
  assert.deepEqual(youtube({ title: 'Band 182- "Song"', author_name: "Label" }), song);
  assert.deepEqual(youtube({ title: "Band 182- 06 Song", author_name: "Label" }), song);
  // A track number can leave a dash with nothing before it; the song is still after the artist's dash.
  assert.equal(youtube({ title: "07 -  - Band 182- Song", author_name: "Label" })?.title, "Song");
});

test("a wide video label stays on the title without hiding the edition", () => {
  for (const label of ["【4K】", "（Official Video）", "［HD］", "〔MV〕", "【HD（4K）】", "【4K）", "〔4K】", "【4K】〔HD〕"]) {
    const title = "Song - Remastered 2011 " + label;
    const song = { title, artist: "Band", type: "track" };
    assert.deepEqual(youtube({ title, author_name: "Band" }), song, label);
    assert.deepEqual(musicVideo("Band – " + title, "Label"), song, label);
  }
  assert.deepEqual(musicVideo("Song - Live 【Remix】", "Band"), { title: "Live 【Remix】", artist: "Song", type: "track" });
  assert.deepEqual(youtube({ title: "Song - Remastered 2011 [4K]", author_name: "Band" }),
    { title: "Song - Remastered 2011", artist: "Band", type: "track" });
});

test("a dash after a guest can identify the recording in a video title", () => {
  for (const title of ["Song feat. A - Live", "Song 𝐟𝐭. A - Remix"]) {
    const song = { title, artist: "Band", type: "track" };
    assert.deepEqual(youtube({ title, author_name: "Band" }), song);
    assert.deepEqual(youtube({ title: "Band - " + title, author_name: "Label" }), song);
  }
});

test("video labels inside a credit or a recording note leave no unmatched brackets", () => {
  const song = (title: string) => youtube({ title, author_name: "Band" })?.title;
  for (const title of ["Song (feat. A (M/V))", "Song [(EP) 公式]", "Song [Lyrics (Band)]", "Song ((HD)) [HQ]"]) {
    assert.equal(song(title), "Song", title);
  }
  assert.equal(song("Song (feat. A (M/V)) - Remastered"), "Song - Remastered");
  assert.equal(song("Song (Subtitle [HQ]) (Live)"), "Song (Live)");
  assert.equal(song("Song [Session (Live)]"), "Song [Session (Live)]");
  assert.equal(musicVideo("Song [(EP) 公式]", "Band")?.title, "Song");
  assert.equal(musicVideo("Song (Live [HD])", "Band"), null);
});

test("out-of-order brackets keep the first closing bracket as the end of a label", () => {
  const song = (title: string) => youtube({ title, author_name: "Band" })?.title;
  assert.equal(song("Song (HD]"), "Song");
  assert.equal(song("Song (Lyrics()"), "Song");
  assert.equal(song("Song [Video :(] (feat. X) :)"), "Song (feat. X) :)");
  assert.equal(song("Song (Live [HD]) (Lyrics()"), "Song)");
  assert.equal(song("Song (M/V)]"), "Song]");
  assert.equal(song("Song (HD) [Unfinished"), "Song [Unfinished");
  assert.equal(song("Song [(] Official)"), "Song [(] Official)");
});

test("a quality or subtitle after the song can have spaces or bars around it", () => {
  for (const label of ["|Lyrics", "–Lyrics", "  -   Lyrics", " |   Lyrics", "   Lyrics", " Lyrics| HD |", " Lyrics HD|",
      " Lyrics|HD", " Lyric4K", "   HQ", "   Full   HD", " // Sub Español + Lyrics // Video Oficial"]) {
    assert.equal(youtube({ title: "Song" + label, author_name: "Band" })?.title, "Song", label);
  }
  for (const title of ["Song Lyrics|XHD", "Song Lyrics HDx|", "Song HDCloud", "Song FullAlbumHD", " Lyrics "]) {
    assert.equal(youtube({ title, author_name: "Band" })?.title, title.trim(), title);
  }
});

test("a video can name an artist with a dash, or carry a music label in brackets", () => {
  assert.deepEqual(musicVideo("Band - Song", "Label"), { title: "Song", artist: "Band", type: "track" });
  assert.equal(musicVideo(" - Song", "Label"), null);
  assert.equal(musicVideo("Letra de A [HD]", "Label"), null);
  assert.deepEqual(musicVideo("Song [Letra]", "Band"), { title: "Song", artist: "Band", type: "track" });
});

test("a final Lyrics label can follow a space without a dash", () => {
  for (const title of ["Song Lyrics", "Song Lyric HD", "Song Lyrics |4K|", "Song - Lyrics HD", "Song Official Video Lyrics"]) {
    assert.equal(youtube({ title, author_name: "Band" })?.title, "Song", title);
  }
  for (const title of ["Lyrics", "SongLyrics", "Lyrics First", "Song Lyrics Tonight"]) {
    assert.equal(youtube({ title, author_name: "Band" })?.title, title);
  }
});

test("a word in another script can continue a name inside a video title", () => {
  for (const title of ["Clip (Official髭男dism)", "Clip [MVティザー]", "Clip (Officialвидео)", "Clip (HD限定)", "曲Official Video", "花Music Video"]) {
    assert.deepEqual(youtube({ title, author_name: "Channel" }), { title, artist: "Channel", type: "track" });
  }
  assert.equal(youtube({ title: "Clip (MV) [HD] Official Video", author_name: "Channel" })?.title, "Clip");
});

test("a mark before a video label belongs to the previous letter or punctuation", () => {
  for (const mark of ["\u200d", "\u064e", "\u3099", "\uff9e", "\u09be", "\u00ad"]) {
    const label = `Clip (${mark}MV)`;
    assert.equal(youtube({ title: label, author_name: "Channel" })?.title, "Clip", label);
    assert.equal(musicVideo(label, "Channel")?.title, "Clip", label);
    for (const title of [`Clip (é${mark}${mark}MV)`, `Clip [MV${mark}]`]) {
      assert.equal(youtube({ title, author_name: "Channel" })?.title, title);
      assert.equal(musicVideo(title, "Channel"), null, title);
    }
  }
});

test("a word that only starts or ends like a video label does not identify a song", () => {
  for (const title of ["Official髭男dism", "Clip [MVティザー]", "Clip (ЖVideoclip)", "曲Official Video", "花Music Video"]) {
    assert.equal(musicVideo(title, "Channel"), null, title);
  }
  for (const title of ["曲 (公式)", "曲 [MV]", "曲 Official Video", "曲 (Videoclip)"]) {
    assert.deepEqual(musicVideo(title, "Channel"), { title: "曲", artist: "Channel", type: "track" });
  }
});

test("YouTube's title is cleaned of the video's decoration, and the channel is the artist", () => {
  const named = youtube(JSON.parse(fixture("youtube-oembed.json")));
  assert.equal(named?.title, "Never Gonna Give You Up");
  assert.equal(named?.artist, "Rick Astley");
  assert.equal(named?.album, undefined);
});

test("Apple Music, Deezer, TIDAL and SoundCloud answers name the item", () => {
  const track = JSON.parse(fixture("itunes-lookup-song.json")).results[0];
  assert.equal(appleMusic({ results: [track] }, "track")?.title, "Never Gonna Give You Up");
  assert.equal(appleMusic({ results: [track] }, "track")?.album, "Whenever You Need Somebody");
  assert.equal(appleMusic({ results: [{ ...track, collectionName: "  " }] }, "track")?.album, undefined);
  assert.equal(appleMusic({ results: [{ ...track, collectionName: " Hits " }] }, "track")?.album, "Hits");
  const song = JSON.parse(fixture("deezer-track.json"));
  assert.equal(deezer({ ...song, duration: 0 }, "track")?.lengthMs, undefined);
  assert.equal(deezer({ ...song, album: { title: "Hits" } }, "album")?.album, undefined);
  assert.equal(deezer({ ...song, album: { title: " Hits " } }, "track")?.album, "Hits");
  assert.equal(deezer({ ...song, album: { title: " " } }, "track")?.album, undefined);
  assert.deepEqual(deezer(JSON.parse(fixture("deezer-track.json")), "track"), { title: "Harder, Better, Faster, Stronger", artist: "Daft Punk", type: "track", lengthMs: 226_000 });
  assert.deepEqual(tidal(fixture("tidal-track.html"), "track"), { title: "Pleasant Relief", artist: "Afterhour Chillout", type: "track" });
  assert.deepEqual(soundCloud(JSON.parse(fixture("soundcloud-oembed.json")), "track"), { title: "Never Be Like You", artist: "Flume", type: "track" });
});

test("unclosed or mismatched wide brackets do not hide a later artist separator", () => {
  assert.deepEqual(youtube({ title: "Band 【Mix - Series】 - Song", author_name: "Chan" }), { title: "Song", artist: "Band 【Mix - Series】", type: "track" });
  assert.deepEqual(youtube({ title: "Band :-( Live- Song", author_name: "Chan" }), { title: "Song", artist: "Band :-( Live", type: "track" });
  assert.deepEqual(youtube({ title: "Band （Live - Song", author_name: "Chan" }), { title: "Song", artist: "Band （Live", type: "track" });
  assert.deepEqual(youtube({ title: "Band （Live - 】 - Song", author_name: "Chan" }), { title: "】 - Song", artist: "Band （Live", type: "track" });
});
