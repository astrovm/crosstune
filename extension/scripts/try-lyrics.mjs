// Runs the shared core's own lyrics finder in node against the live sites, as the panel asks them, and prints
// what it found. Read-only: it asks the same public endpoints the panel does.
//   npm run core && node scripts/try-lyrics.mjs <title> <artist> [lengthMs]
//   TRACE=1 node scripts/try-lyrics.mjs ...    also each request's status and its host and path

import { Showing, Song, coreInNode } from "./node-core.ts";
import { send } from "../src/browser.ts";

const [title, artist, length] = process.argv.slice(2);
if (title === undefined || artist === undefined) {
  console.error("usage: node scripts/try-lyrics.mjs <title> <artist> [lengthMs]");
  process.exit(2);
}
const lengthMs = length === undefined ? undefined : Number(length);
const song = Song.of({ host: "open.spotify.com", title, artist, album: "", lengthMs });
if (song === undefined) {
  console.error("That names no song.");
  process.exit(2);
}
const traced = (sent) => {
  const { host, pathname } = new URL(sent.url);
  const asked = send(sent);
  asked.done.then(({ status }) => console.error(`${status}  ${host}${pathname}`), (error) => console.error(`${error}  ${host}${pathname}`));
  return asked;
};
const core = coreInNode("", process.env.TRACE ? { send: traced } : {});
const kept = new Promise(() => {});
const started = Date.now();
const say = (step, look) => {
  const showing = new Showing(lengthMs);
  showing.found(look);
  const sheet = showing.sheet();
  const words = showing.outcome === "words" ? `${sheet.isTimed ? "timed" : "untimed"}, ${sheet.lines().length} lines` : showing.outcome;
  console.log(`${step}: ${words}  (${Date.now() - started} ms)`);
};
const first = await core.look(song, kept);
say("first", first);
if (!first.isFinal) say("retimed", await core.retimed(song, first, kept));
