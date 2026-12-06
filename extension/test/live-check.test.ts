import assert from "node:assert/strict";
import { test } from "node:test";
import { readFileSync } from "node:fs";
import type { Decision } from "../src/destination.ts";
import { serviceFor, type Service } from "../src/services.ts";
import { exitStatus, readChecks, runChecks, summarize, type Check, type Outcome } from "../scripts/live-check.ts";

const checks = [
  { title: "Never Gonna Give You Up", type: "track", url: "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", destination: "applemusic" },
  { title: "Discovery", type: "album", url: "https://www.deezer.com/album/302127", destination: "tidal" },
  { title: "Daft Punk", type: "artist", url: "https://music.apple.com/us/artist/daft-punk/5468295", destination: "deezer" },
] as const satisfies readonly Check[];

function baselines(): Check[] {
  const file = new URL("../scripts/live-check-links.json", import.meta.url);
  return readChecks(JSON.parse(readFileSync(file, "utf8")));
}

test("the checked-in baselines are distinct, cross-service links with an exact lookup", () => {
  assert.ok(baselines().length > 0);
  assert.throws(() => readChecks([]), /no links/);
  assert.throws(() => readChecks([{ ...checks[0], destination: "unknown" }]), /Invalid baseline/);
  assert.throws(() => readChecks([checks[0], checks[0]]), /duplicate/);
  assert.throws(() => readChecks([{ ...checks[0], destination: "spotify" }]), /Invalid link/);
  assert.throws(() => readChecks([{ ...checks[0], type: "artist" }]), /Invalid link/);
  assert.throws(() => readChecks([{ ...checks[0], destination: "amazonmusic" }]), /no exact lookup/);
  assert.throws(() => readChecks([{ ...checks[1], destination: "spotify" }]), /no exact lookup/);
  assert.throws(() => readChecks([{ ...checks[2], destination: "youtube" }]), /no exact lookup/);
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
  assert.match(report.body, /<!-- crosstune-live-matcher -->/);
  assert.match(report.body, /Daft Punk/);
  assert.match(report.body, /leave, search, direct/);
  assert.doesNotMatch(report.body, /Never Gonna Give You Up|Discovery|never-print-this-title/);
  for (const text of ["extension/scripts/live-check-links.json", "COUNTRY=US node extension/scripts/live-check.ts",
    "COUNTRY=US TRACE=1 node extension/scripts/try.mjs '<url>' <destination>"]) {
    assert.ok(report.body.includes(text), text);
  }
});

test("when the last unmatched link recovers on attempt two, skip the second wait", async () => {
  let tries = 0;
  const pauses: number[] = [];
  const results = await runChecks([checks[0]], async () => decision(++tries === 1 ? "leave" : "exact"),
    async (ms) => { pauses.push(ms); });
  assert.deepEqual(pauses, [120_000]);
  assert.deepEqual(results[0]?.outcomes, ["leave", "exact"]);
  assert.equal(summarize(results).status, "healthy");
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

test("a single provider closing does not hide a regression as a wide outage", async () => {
  const samples = baselines();
  for (const closed of ["applemusic", "spotify", "deezer", "tidal", "soundcloud", "youtubemusic"]) {
    const provider = (service: Service | null) => service === "youtube" ? "youtubemusic" : service;
    const results = await runChecks(samples, async (url, destination) => {
      const unavailable = provider(serviceFor(url)) === closed || provider(destination) === closed ||
        (destination === "tidal" && closed === "deezer");
      return decision(unavailable ? "leave" : "exact");
    }, async () => {});
    const failed = results.filter(({ outcomes }) => outcomes.at(-1) !== "exact");
    assert.ok(failed.length > 0, closed);
    assert.equal(summarize(results).status, "regression", `${closed} closure lost ${failed.length} of ${samples.length}`);
  }
});

test("dry-run regressions and wide outages fail, but a write-enabled regression reaches the reporter", () => {
  assert.equal(exitStatus("regression", true), 1);
  assert.equal(exitStatus("regression", false), 0);
  for (const dryRun of [true, false]) {
    assert.equal(exitStatus("healthy", dryRun), 0);
    assert.equal(exitStatus("inconclusive", dryRun), 1);
  }
});

test("the failing set changes only when a source/destination pair changes", () => {
  const a = { check: checks[0], outcomes: ["leave"] as const };
  const b = { check: checks[1], outcomes: ["search"] as const };
  const other = { check: checks[2], outcomes: ["exact"] as const };
  // Enough successful links that two failures count as a regression.
  const report = (first: typeof a | typeof b, second: typeof a | typeof b | typeof other) =>
    summarize([first, second, other, other]);
  const hash = (body: string) => {
    const match = body.match(/<!-- crosstune-live-matcher-links: ([0-9a-f]{64}) -->/);
    assert.ok(match?.[1]);
    return match[1];
  };
  const key = hash(report(a, b).body);
  assert.equal(hash(report(b, a).body), key);
  assert.equal(hash(summarize([{ ...a, outcomes: ["search"] }, { ...b, outcomes: ["leave"] }, other, other]).body), key);
  assert.notEqual(hash(report(a, other).body), key);
  assert.notEqual(hash(summarize([{ ...a, check: { ...a.check, url: b.check.url } }, b, other, other]).body), key);
});
