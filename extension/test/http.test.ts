import assert from "node:assert/strict";
import { createServer, type IncomingHttpHeaders } from "node:http";
import type { AddressInfo } from "node:net";
import { test } from "node:test";
import { realFetcher, Unreachable } from "../src/http.ts";

/** A server on this computer that answers each request with [status] and [headers], once [answering] says, and keeps what it was sent. */
async function serving(status: number, headers: Record<string, string>, answering: Promise<void> = Promise.resolve()) {
  const sent: IncomingHttpHeaders[] = [];
  const server = createServer((request, response) => {
    sent.push(request.headers);
    void answering.then(() => response.writeHead(status, headers).end("{}"));
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  const close = (): Promise<void> =>
    new Promise<void>((resolve) => {
      server.closeAllConnections();
      server.close(() => resolve());
    });
  return { url: `http://127.0.0.1:${port}/`, sent, close };
}

test("how long a busy service asks to be left alone is read, and what the extension says it is is what's sent", async () => {
  const busy = await serving(503, { "Retry-After": "3" });
  try {
    const reply = await realFetcher(5_000)(busy.url, { headers: { "User-Agent": "Crosstune/test (https://github.com/astrovm/crosstune)" } });
    assert.equal(reply.status, 503);
    assert.equal(reply.retryAfter, "3");
    // Node sends the User-Agent given, as Firefox does; Chrome sends its own (see MUSICBRAINZ_CLIENT).
    assert.equal(busy.sent[0]?.["user-agent"], "Crosstune/test (https://github.com/astrovm/crosstune)");
  } finally {
    await busy.close();
  }
  const quiet = await serving(200, {});
  try {
    assert.equal((await realFetcher(5_000)(quiet.url)).retryAfter, undefined);
  } finally {
    await quiet.close();
  }
});

test("a request given up on by its own signal is no answer", async () => {
  let answer = (): void => {};
  const slow = await serving(200, {}, new Promise<void>((resolve) => (answer = resolve)));
  try {
    const given = new AbortController();
    const asking = realFetcher(5_000)(slow.url, { signal: given.signal });
    given.abort();
    await assert.rejects(asking, Unreachable);
  } finally {
    answer();
    await slow.close();
  }
});
