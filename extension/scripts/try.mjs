// Runs the extension's own resolution logic in node against the live services and prints where
// a link would go. Read-only: it asks the same public endpoints the extension does.
//   node scripts/try.mjs <url> <service>        service: spotify youtubemusic youtube applemusic deezer tidal soundcloud amazonmusic
//   TRACE=1 node scripts/try.mjs <url> <service>    also each request: when it started and ended, its status and its host and path

import { decide } from "../src/destination.ts";
import { realFetcher } from "../src/http.ts";
import { SERVICES, isService } from "../src/services.ts";

const [url, service] = process.argv.slice(2);
if (url === undefined || !isService(service)) {
  console.error(`usage: node scripts/try.mjs <url> <${SERVICES.join("|")}>`);
  process.exit(2);
}
const started = Date.now();
const fetcher = realFetcher(5000);
/** The same fetcher, printing each request as it ends; no query, so no title or artist, and no header. */
const traced = async (asked, init) => {
  const from = Date.now() - started;
  const { host, pathname } = new URL(asked);
  const line = (status) => console.error(`${String(from).padStart(5)}-${String(Date.now() - started).padStart(5)} ms  ${status}  ${host}${pathname}`);
  try {
    const reply = await fetcher(asked, init);
    line(reply.status);
    return reply;
  } catch (error) {
    line(String(error));
    throw error;
  }
};
const decision = await decide(url, service, { fetch: process.env.TRACE ? traced : fetcher, country: process.env.COUNTRY ?? "" });
const took = `${Date.now() - started} ms`;
console.log(decision.kind === "go" ? `${decision.how.padEnd(6)} ${decision.url}  (${took})` : `leave  ${url}  (${took})`);
