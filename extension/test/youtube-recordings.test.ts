import assert from "node:assert/strict";
import { test } from "node:test";
import { Apis } from "../src/apis.ts";
import { decide } from "../src/destination.ts";
import { lookFor } from "../src/matcher.ts";
import type { Metadata } from "../src/services.ts";
import { internet, spotifyEmbed } from "./support.ts";

const song: Metadata = { title: "Fake Song", artist: "Band", type: "track" };

function row(time: string, id = "first000000", name = song.title, artist = song.artist, album = "Album") {
  return {
    musicResponsiveListItemRenderer: {
      playlistItemData: { videoId: id },
      flexColumns: [name, [artist, album, time].join(" • ")].map((text) => ({
        musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text }] } },
      })),
    },
  };
}

function find(link: Metadata, ...contents: ReturnType<typeof row>[]) {
  const net = internet([["https://music.youtube.com/youtubei/v1/search", JSON.stringify({ contents })]]);
  return lookFor("youtubemusic", link, new Apis(net.fetch, "US"));
}

const first = { kind: "found", url: "https://music.youtube.com/watch?v=first000000" };
const second = { kind: "found", url: "https://music.youtube.com/watch?v=second00000" };

test("YouTube Music does not open a much longer namesake for a short song", async () => {
  const short = { ...song, lengthMs: 90_000 };
  assert.deepEqual(await find(short, row("4:00")), { kind: "missing" });
  assert.deepEqual(await find(short, row("4:00"), row("1:35", "second00000")), second);
  assert.deepEqual(await find(short, row("3:00")), first);
  assert.deepEqual(await find(short, row("3:01"), row("2:00", "second00000")), second);
  assert.deepEqual(await find(short, row("2:00"), row("1:38", "second00000")), second);
  assert.deepEqual(await find({ ...song, lengthMs: 5_000 }, row("0:13")), first);
});

test("YouTube Music keeps ordinary edits and songs of unknown length", async () => {
  assert.deepEqual(await find({ ...song, lengthMs: 210_000 }, row("4:30")), first);
  assert.deepEqual(await find(song, row("4:00")), first);
  assert.deepEqual(await find({ ...song, lengthMs: 0 }, row("4:00")), first);
  assert.deepEqual(await find({ ...song, lengthMs: 90_000 }, row("")), first);
});

test("neither an unrelated artist nor a numbered part is a plain title in another script", async () => {
  assert.deepEqual(await find({ ...song, artist: "偽バンド", lengthMs: 90_000 }, row("1:30")), { kind: "missing" });
  assert.deepEqual(await find(song, row("1:30", "first000000", "偽の歌 Pt.2")), { kind: "missing" });
});

test("a short Spotify link searches YouTube when only the much longer song is available", async () => {
  const net = internet([
    ["https://open.spotify.com/embed/track/", spotifyEmbed(song.title, song.artist, 90_000)],
    ["https://open.spotify.com/track/", '<meta property="og:description" content="Band · Album · Song · 2026"/>'],
    ["https://music.youtube.com/youtubei/v1/search", JSON.stringify({ contents: [row("4:00")] })],
  ]);
  assert.deepEqual(await decide("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", "youtube", { fetch: net.fetch, country: "US" }), {
    kind: "go",
    how: "search",
    url: "https://www.youtube.com/results?search_query=Fake%20Song%20Band",
  });
});

test("YouTube Music checks only playable songs and leaves album results alone", async () => {
  assert.deepEqual(await find(song, row("1:30", ""), row("1:30", "second00000")), second);
  const album = row("4:00", "", song.title, "Album", song.artist);
  for (const type of ["album", "artist"] as const) {
    const contents = ["", type + "Id"].map((browseId) => ({
      musicResponsiveListItemRenderer: {
        ...album.musicResponsiveListItemRenderer,
        navigationEndpoint: { browseEndpoint: { browseId } },
      },
    }));
    const net = internet([["https://music.youtube.com/youtubei/v1/search", JSON.stringify({ contents })]]);
    assert.deepEqual(await lookFor("youtubemusic", { ...song, type, lengthMs: 90_000 }, new Apis(net.fetch, "US")), {
      kind: "found",
      url: type === "album" ? "https://music.youtube.com/browse/albumId" : "https://music.youtube.com/channel/artistId",
    });
  }
});
