// Runs the shared core's own resolution in node against the live services, as the extension asks them, and prints
// where a link would go. Read-only: it asks the same public endpoints the extension does.
//   npm run core && node scripts/try.mjs <url> <service>        service: spotify youtubemusic youtube applemusic deezer tidal soundcloud amazonmusic
//   TRACE=1 node scripts/try.mjs <url> <service>    also each request: when it started and ended, its status and its host and path

import { send } from "../src/browser.ts";
import { redirected, services } from "./node-core.ts";

const [url, service] = process.argv.slice(2);
const known = services().map(({ id }) => id);
if (url === undefined || !known.includes(service)) {
  console.error(`usage: node scripts/try.mjs <url> <${known.join("|")}>`);
  process.exit(2);
}
const started = Date.now();
/** Asks the same, printing each request as it ends; no query, so no title or artist, and no header. */
const traced = (sent) => {
  const from = Date.now() - started;
  const { host, pathname } = new URL(sent.url);
  const line = (status) => console.error(`${String(from).padStart(5)}-${String(Date.now() - started).padStart(5)} ms  ${status}  ${host}${pathname}`);
  const asked = send(sent);
  asked.done.then(({ status }) => line(status), (error) => line(String(error)));
  return asked;
};
const found = await redirected(url, service, process.env.COUNTRY ?? "", process.env.TRACE ? { send: traced } : {});
const took = `${Date.now() - started} ms`;
console.log(found === undefined ? `leave  ${url}  (${took})` : `${found.how.padEnd(6)} ${found.url}  (${took})`);
