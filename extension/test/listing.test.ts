import assert from "node:assert/strict";
import { readdirSync } from "node:fs";
import { test, type TestContext } from "node:test";
import { Song, coreInNode } from "../scripts/node-core.ts";
import { PLAYING, read, web } from "./support.ts";

/**
 * How the stores and the docs name each site the lyrics panel sends a song's title and artist to, by where it's
 * asked. The core decides whom to ask, so the first test below learns it from what the core does.
 */
const LYRICS: Record<string, readonly string[]> = {
  "lrclib.net": ["LRCLIB"],
  "music.youtube.com": ["YouTube Music"],
  "music.163.com": ["NetEase Cloud Music", "网易云音乐", "網易雲音樂"],
  "solr.sscdn.co": ["Letras"],
  "genius.com": ["Genius"],
  "itunes.apple.com": ["Apple"],
  "api.deezer.com": ["Deezer"],
  "musicbrainz.org": ["MusicBrainz"],
};

/** Where it sends the song's lines once translation is turned on. */
const TRANSLATORS: Record<string, readonly string[]> = {
  "clients5.google.com": ["Google Translate", "Google Tradutor"],
  "api.mymemory.translated.net": ["MyMemory"],
};

function namesEverySite(text: string, where: string): void {
  for (const [site, names] of [...Object.entries(LYRICS), ...Object.entries(TRANSLATORS)]) {
    assert.ok(names.some((name) => text.includes(name)), `${where} doesn't name ${site}`);
  }
}

const never = Promise.withResolvers<void>().promise;

/** Who is asked for the song's words when each way of failing in [answers] sends the look on to the next. */
async function askedFor(t: TestContext, answers: Record<string, object>): Promise<string[]> {
  const known = web(t, answers);
  const song = Song.of({ ...PLAYING, title: "Song (feat. Guest)", lengthMs: 200_000 });
  assert.ok(song);
  await coreInNode("US").look(song, never);
  return known.asked.map(({ url }) => new URL(url).host);
}

/** What YouTube Music and Deezer say of a song by an artist they name otherwise, so it's asked who that is. */
const BY_ANOTHER_NAME: Record<string, object> = (() => {
  const column = (text: string) => ({ musicResponsiveListItemFlexColumnRenderer: { text: { runs: [{ text }] } } });
  const song = { flexColumns: [column("Song"), column("Other • Album • 3:20")], playlistItemData: { videoId: "aaaaaaaaaaa" } };
  const deezers = { id: 1, title: "Song", duration: 200, artist: { id: 2, name: "Other" }, album: { title: "Album" } };
  return {
    "https://music.youtube.com/": { contents: [{ musicResponsiveListItemRenderer: song }] },
    "https://api.deezer.com/search/artist": { data: [{ id: 2, name: "Other" }] },
    "https://api.deezer.com/": { data: [deezers] },
  };
})();

test("the sites named are the ones the core asks", async (t) => {
  const nothing = { response: { sections: [], docs: [] }, result: { songs: [] }, results: [], data: [] };
  const ways: Record<string, object>[] = [{}, { "https://": nothing }, { ...BY_ANOTHER_NAME, "https://": nothing }];
  const lyrics = new Set<string>();
  for (const answers of ways) for (const host of await askedFor(t, answers)) lyrics.add(host);
  assert.deepEqual([...lyrics].sort(), Object.keys(LYRICS).sort());
  const known = web(t);
  await coreInNode().translate(["Hola"], "en", never);
  assert.deepEqual([...new Set(known.asked.map(({ url }) => new URL(url).host))].sort(), Object.keys(TRANSLATORS).sort());
});

test("each store listing names every site the lyrics are looked for on, and translated by", () => {
  const listing: Record<string, { description: string }> = JSON.parse(read("store/listing.json"));
  assert.equal(Object.keys(listing).length, 16);
  for (const [locale, { description }] of Object.entries(listing)) namesEverySite(description, `listing.json's ${locale}`);
});

test("each store listing says who's asked for a song that goes to another service than its own search", () => {
  const listing: Record<string, { description: string }> = JSON.parse(read("store/listing.json"));
  for (const [locale, { description }] of Object.entries(listing)) {
    const said = description.split(/[.。।]/u).filter((sentence) => sentence.includes("ListenBrainz"));
    assert.equal(said.length, 1, locale);
    // TIDAL's search needs an account, so Deezer's finds the song's code.
    for (const name of ["Spotify", "MusicBrainz", "TIDAL", "Deezer"]) assert.ok(said[0]?.includes(name), `${locale}: ${name}`);
  }
});

test("the stores' answers, README and every privacy page name them too", () => {
  namesEverySite(read("store/README.md"), "extension/store/README.md");
  const readme = read("../README.md");
  const heading = readme.indexOf("\n## Privacy\n");
  assert.ok(heading >= 0, "README has no Privacy section");
  const privacy = readme.slice(heading + 1);
  const extension = privacy.indexOf("The [browser extension]");
  assert.ok(extension >= 0, "README's Privacy has no line on the browser extension");
  // Only that line: a site named further down, in another section, doesn't count.
  const end = privacy.indexOf("\n", extension);
  namesEverySite(privacy.slice(extension, end < 0 ? undefined : end), "README's Privacy");
  const strings = readdirSync(new URL("../../site/strings/", import.meta.url)).filter((name) => name.endsWith(".json"));
  assert.equal(strings.length, 16);
  for (const name of strings) {
    const body: [string, string][] = JSON.parse(read(`../site/strings/${name}`))["privacy_body"];
    // The paragraph on the extension, the only one that names Brave, which no language changes.
    const extension = body.find(([, text]) => /\bBrave\b/.test(text));
    assert.ok(extension, `${name} has no paragraph on the extension`);
    namesEverySite(extension[1], `${name}'s privacy page`);
  }
});
