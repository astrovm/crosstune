import assert from "node:assert/strict";
import { test } from "node:test";
import { readFileSync } from "node:fs";
import type { Decision } from "../src/destination.ts";
import type { Service } from "../src/services.ts";
import { readChecks, runChecks, summarize, type Check, type Outcome } from "../scripts/live-check.ts";

const checks = [
  { title: "Never Gonna Give You Up", type: "track", url: "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", destination: "applemusic" },
  { title: "Discovery", type: "album", url: "https://www.deezer.com/album/302127", destination: "tidal" },
  { title: "Daft Punk", type: "artist", url: "https://music.apple.com/us/artist/daft-punk/5468295", destination: "deezer" },
] as const satisfies readonly Check[];

test("the checked-in baselines are distinct, cross-service links of the declared type", () => {
  const file = new URL("../scripts/live-check-links.json", import.meta.url);
  assert.ok(readChecks(JSON.parse(readFileSync(file, "utf8"))).length > 0);
  assert.throws(() => readChecks([]), /no links/);
  assert.throws(() => readChecks([{ ...checks[0], destination: "unknown" }]), /Invalid baseline/);
  assert.throws(() => readChecks([checks[0], checks[0]]), /duplicate/);
  assert.throws(() => readChecks([{ ...checks[0], destination: "spotify" }]), /Invalid link/);
  assert.throws(() => readChecks([{ ...checks[0], type: "artist" }]), /Invalid link/);
});

function decision(outcome: Outcome): Decision {
  return outcome === "leave" ? { kind: "leave" } : { kind: "go", how: outcome, url: "https://example.com/never-print-this-title" };
}

test("only links still missing an exact match are retried, twice, two minutes apart", async () => {
  const scripted: Partial<Record<Service, Outcome[]>> = {
    applemusic: ["exact"],
    tidal: ["search", "exact"],
    deezer: ["leave", "search", "direct"],
  };
  const calls: (Service | number)[] = [];
  const results = await runChecks(checks, async (url, destination) => {
    assert.equal(url, checks.find((check) => check.destination === destination)?.url);
    calls.push(destination);
    const next = scripted[destination]?.shift();
    assert.ok(next);
    return decision(next);
  }, async (ms) => { calls.push(ms); });
  assert.deepEqual(calls, ["applemusic", "tidal", "deezer", 120_000, "tidal", "deezer", 120_000, "deezer"]);
  assert.deepEqual(results.map((result) => result.outcomes), [["exact"], ["search", "exact"], ["leave", "search", "direct"]]);
  const report = summarize(results);
  assert.equal(report.status, "regression");
  assert.match(report.body, /Daft Punk/);
  assert.match(report.body, /leave, search, direct/);
  assert.doesNotMatch(report.body, /Never Gonna Give You Up|Discovery|never-print-this-title/);
});

test("an exact first round skips both waits and gives the recovery comment", async () => {
  const results = await runChecks(checks, async () => decision("exact"), async () => assert.fail("No failed links"));
  const report = summarize(results);
  assert.equal(report.status, "healthy");
  assert.match(report.body, /All 3 fixed links matched exactly/);
});

test("strictly more than half the links failing makes the run inconclusive, not a regression", () => {
  for (let total = 1; total <= 17; total++) {
    for (let failed = 0; failed <= total; failed++) {
      const results = Array.from({ length: total }, (_, index) => ({
        check: checks[0],
        outcomes: index >= failed ? ["leave", "exact"] as const : ["search", "leave", "search"] as const,
      }));
      const report = summarize(results);
      assert.equal(report.status, failed === 0 ? "healthy" : failed * 2 > total ? "inconclusive" : "regression");
      if (report.status === "inconclusive") {
        assert.match(report.body, new RegExp(`${failed} of ${total}`));
        assert.match(report.body, /no issue was changed/);
      }
    }
  }
});
