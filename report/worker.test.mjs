// Run with: node --test "report/*.test.mjs"
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import * as all from "./worker.js";
import worker, { kindOf, networkDayKey, readReport, sameKey } from "./worker.js";

/** How many values the Worker binds to a report before its limits: when it came in, then each column. */
const REPORT_VALUES = 27;

/**
 * D1 and the rate limit, as a test needs them: the reports saved, with the values of their columns, when they came
 * in and all that was bound; every other statement asked; and whether the limit lets one through. Every statement
 * changes a row and finds no reason to turn a report away, so no count is ever reached.
 */
function env({ allowed = true } = {}) {
  const saved = [];
  const asked = [];
  const keys = [];
  const execute = (sql, values) => {
    if (sql.startsWith("INSERT INTO reports ")) saved.push({ sql, values: values.slice(1, REPORT_VALUES), at: values[0], bound: values });
    else asked.push({ sql, values });
    return { results: [{ why: null }], meta: { changes: 1 } };
  };
  return { saved, asked, keys, NETWORK_KEY: "made-up-key", DB: d1(execute), LIMIT: { limit: async ({ key }) => (keys.push(key), { success: allowed }) } };
}

/**
 * D1 as the Worker sees it, over [execute], which runs one statement's SQL with its values at once and gives what D1
 * would: { results, meta: { changes } }. A statement runs as it is, with no values, or bound to some. A batch is one
 * transaction: [begin], then each statement in turn, then [commit]; if one fails, [rollback] and the error, so none
 * of it stays. [away] is awaited before and after each call to D1, as the network is.
 */
function d1(execute, { away = () => null, begin = () => {}, commit = () => {}, rollback = () => {} } = {}) {
  const statement = (sql, values) => {
    const now = () => execute(sql, values);
    const later = async (pick) => {
      await away();
      const result = now();
      await away();
      return pick(result);
    };
    return {
      now,
      run: () => later((it) => it),
      all: () => later((it) => it),
      first: () => later((it) => it.results[0] ?? null),
    };
  };
  return {
    prepare: (sql) => ({ ...statement(sql, []), bind: (...values) => statement(sql, values) }),
    batch: async (statements) => {
      await away();
      begin();
      let results;
      try {
        results = statements.map((it) => it.now());
      } catch (error) {
        rollback();
        throw error;
      }
      commit();
      await away();
      return results;
    },
  };
}

/** A request, with what Cloudflare tells of its sender in [cf]. */
function post(body, { path = "/reports", method = "POST", headers = {}, cf = { asn: 64500 } } = {}) {
  const request = new Request(`https://report.crosstune.cc${path}`, {
    method,
    // What every version of the app sends, through OkHttp.
    headers: { "CF-Connecting-IP": "203.0.113.7", "Content-Type": "application/json; charset=utf-8", ...headers },
    body: method === "GET" ? undefined : typeof body === "string" ? body : JSON.stringify(body),
  });
  return Object.defineProperty(request, "cf", { value: cf });
}

const song = {
  version: "2.12.0",
  android: "15 (35)",
  comment: "  The chorus comes late  ",
  song: {
    title: "Demo", artist: "Band", app: "YouTube Music", timed: true, synced: true, sung: false, lengthMs: 220937,
    source: "letras, timed by lrclib",
    timing: [{ line: "Take me I'm yours", timedMs: 34210, heardMs: 32900 }],
  },
};

test("a report is kept, with only what a report has", async () => {
  const e = env();
  const response = await worker.fetch(post({ ...song, ip: "198.51.100.1", extra: "dropped" }), e);
  assert.equal(response.status, 204);
  assert.equal(e.saved.length, 1);
  assert.deepEqual(e.saved[0].values, [
    "2.12.0", "15 (35)", "Demo", "Band", "YouTube Music", 1, 1, 0, 220937, "letras, timed by lrclib",
    JSON.stringify([{ line: "Take me I'm yours", timedMs: 34210, heardMs: 32900 }]), "The chorus comes late", null,
    // An app from before reports about timing sends none of what they add, nor a recording, and it's no wrong reading.
    // Reports from older apps can have no id.
    null, null, null, null, null, null,
    null, null, null, null, null, null, null,
  ]);
  // The address only counts against the limit.
  assert.deepEqual(e.keys, ["203.0.113.7"]);
  assert.ok(!JSON.stringify(e.saved).includes("203.0.113.7"));
});

test("an insert binds one value for each column it names", async () => {
  const e = env();
  assert.equal((await worker.fetch(post(song), e)).status, 204);
  const named = e.saved[0].sql.match(/INSERT INTO reports \(([^)]+)\) SELECT ([?\d, ]+) WHERE /);
  assert.ok(named);
  const columns = named[1].split(",").map((part) => part.trim());
  const marks = named[2].split(",").map((part) => part.trim());
  assert.equal(columns.length, REPORT_VALUES);
  assert.deepEqual(marks, columns.map((_, i) => `?${i + 1}`));
  // Then the day, the network's key, its number for the kind and the report's size, which only the limits read.
  assert.equal(e.saved[0].bound.length, REPORT_VALUES + 4);
  assert.equal(columns[0], "at");
  assert.equal(columns[19], "recording");
  assert.deepEqual(columns.slice(20), ["lyric_line", "word", "reading_shown", "reader", "language", "right_reading", "report_id"]);
});

test("a report about the app, with no song, is kept too", async () => {
  const e = env();
  assert.equal((await worker.fetch(post({ version: "2.12.0", comment: "Hi" }), e)).status, 204);
  assert.deepEqual(e.saved[0].values, ["2.12.0", null, null, null, null, null, null, null, null, null, null, "Hi", ...Array(14).fill(null)]);
});

test("anything else is turned away, and nothing kept", async () => {
  const e = env();
  assert.equal((await worker.fetch(post(song, { path: "/" }), e)).status, 404);
  assert.equal((await worker.fetch(post(song, { method: "GET" }), e)).status, 405);
  assert.equal((await worker.fetch(post("not json"), e)).status, 400);
  assert.equal((await worker.fetch(post([song]), e)).status, 400);
  assert.equal((await worker.fetch(post({ ...song, version: " " }), e)).status, 400);
  assert.equal((await worker.fetch(post({ ...song, song: "Demo" }), e)).status, 400);
  assert.equal((await worker.fetch(post({ ...song, song: { ...song.song, artist: 7 } }), e)).status, 400);
  assert.equal((await worker.fetch(post({ ...song, song: { ...song.song, timing: "late" } }), e)).status, 400);
  assert.equal((await worker.fetch(post({ ...song, song: { ...song.song, timing: [{ line: "x", timedMs: -1, heardMs: 0 }] } }), e)).status, 400);
  assert.equal((await worker.fetch(post({ ...song, song: { ...song.song, timing: [7] } }), e)).status, 400);
  assert.equal(e.saved.length, 0);
});

test("too much is turned away before it's read", async () => {
  const e = env();
  const declared = post(song, { headers: { "Content-Length": String(48 * 1024 + 1) } });
  assert.equal((await worker.fetch(declared, e)).status, 413);
  assert.equal(declared.bodyUsed, false);
  const big = { ...song, comment: "x".repeat(60 * 1024) };
  assert.equal((await worker.fetch(post(big), e)).status, 413);
  // Even when it says it's small.
  assert.equal((await worker.fetch(post(big, { headers: { "Content-Length": "10" } }), e)).status, 413);
  assert.equal(e.saved.length, 0);
});

test("a report passed on by the old address isn't counted again", async () => {
  const e = { ...env({ allowed: false }), FORWARD_KEY: "made-up-key" };
  assert.equal((await worker.fetch(post(song, { headers: { "X-Crosstune-Passed-On": "made-up-key" } }), e)).status, 204);
  assert.deepEqual(e.keys, []);
  // Another key, or none set here, and it's counted like any report.
  assert.equal((await worker.fetch(post(song, { headers: { "X-Crosstune-Passed-On": "another" } }), e)).status, 429);
  const none = env({ allowed: false });
  assert.equal((await worker.fetch(post(song, { headers: { "X-Crosstune-Passed-On": "" } }), none)).status, 429);
  assert.equal(e.saved.length, 1);
});

test("the old address's key is compared in constant time, by digests of the same length", async (t) => {
  assert.equal(await sameKey("made-up-key", "made-up-key"), true);
  for (const given of ["made-up-kez", "made-up-key ", "made", "", null, undefined]) assert.equal(await sameKey(given, "made-up-key"), false, String(given));
  assert.equal(await sameKey("made-up-key", undefined), false);
  assert.equal(await sameKey("", ""), false);
  // Both go through SHA-256 first, so how long the compare takes says nothing of how much of the key was right.
  const digest = t.mock.method(crypto.subtle, "digest");
  await sameKey("made-up-kez", "made-up-key");
  assert.equal(digest.mock.callCount(), 2);
  // And the Worker uses it.
  const e = { ...env({ allowed: false }), FORWARD_KEY: "made-up-key" };
  await worker.fetch(post(song, { headers: { "X-Crosstune-Passed-On": "made-up-key" } }), e);
  assert.ok(digest.mock.callCount() >= 4);
});

test("past the limit, nothing is kept", async () => {
  const e = env({ allowed: false });
  assert.equal((await worker.fetch(post(song), e)).status, 429);
  assert.equal(e.saved.length, 0);
});

test("texts are cut to their longest, and blank ones are none", () => {
  const report = readReport(JSON.stringify({ version: "2.12.0", comment: "é".repeat(3000), android: "" }));
  assert.equal(report.comment.length, 2000);
  assert.equal(report.android, null);
});

test("a song's details that aren't what they should be are left out", () => {
  const report = readReport(JSON.stringify({ version: "2.12.0", song: { title: "Demo", artist: "Band", timed: "yes", lengthMs: 1.5, timing: [] } }));
  assert.equal(report.timed, null);
  assert.equal(report.lengthMs, null);
  assert.equal(report.timing, null);
  // More lines put in time than a report keeps: the first 300 are kept, and the report with them. The app doesn't
  // cut them itself, and a report turned away for it would be lost.
  const many = Array.from({ length: 450 }, (_, i) => ({ line: `line ${i}`, timedMs: i, heardMs: i }));
  const kept = JSON.parse(readReport(JSON.stringify({ version: "2.12.0", song: { title: "Demo", artist: "Band", timing: many } })).timing);
  assert.equal(kept.length, 300);
  assert.deepEqual([kept[0].line, kept[299].line], ["line 0", "line 299"]);
  // Past the 300th, a line isn't looked at, so one that isn't a line put in time costs nothing.
  assert.equal(JSON.parse(readReport(JSON.stringify({ version: "2.12.0", song: { title: "Demo", artist: "Band", timing: [...many, 7] } })).timing).length, 300);
  assert.equal(readReport(JSON.stringify({ version: "2.12.0", song: { title: "Demo", artist: "Band", timing: [7, ...many] } })), null);
});

test("reports older than the policy allows are deleted", async () => {
  const keeping = env();
  await worker.scheduled({}, keeping);
  assert.deepEqual(keeping.asked[0], { sql: "DELETE FROM reports WHERE at < datetime('now', ?)", values: ["-180 days"] });
});

test("every export is one the Workers runtime can start with", () => {
  // It takes each export for an entrypoint, and won't start at all on a constant.
  for (const [name, value] of Object.entries(all)) {
    assert.ok(typeof value === "function" || (name === "default" && typeof value.fetch === "function"), name);
  }
});

test("a problem the app found by itself says which, and one it doesn't know is none", async () => {
  const e = env();
  await worker.fetch(post({ version: "2.12.0", problem: "no_lyrics", song: { title: "Demo", artist: "Band" } }), e);
  await worker.fetch(post({ version: "2.12.0", problem: "<script>", song: { title: "Demo", artist: "Band" } }), e);
  assert.deepEqual(e.saved.map((it) => it.values[12]), ["no_lyrics", null]);
});

/** A report about the words' timing, as the app sends it, with what it adds. */
const timing = {
  ...song,
  problem: "timed_by_hand",
  song: {
    ...song.song,
    appPackage: "org.kde.kdeconnect_tp", speed: 1, leadMs: -1450, earlyMs: 400,
    log: "1000 said 5000 at 1000 playing true speed 1.0, kept 5000 at 1000\n2000 lines in time 50590>52000",
  },
};

test("a report about timing keeps the app followed, its speed, the lead and the log", async () => {
  const e = env();
  assert.equal((await worker.fetch(post(timing), e)).status, 204);
  assert.deepEqual(e.saved[0].values.slice(12), [
    "timed_by_hand", "org.kde.kdeconnect_tp", 1, -1450, 400,
    "1000 said 5000 at 1000 playing true speed 1.0, kept 5000 at 1000\n2000 lines in time 50590>52000", null,
    null, null, null, null, null, null, null,
  ]);
  assert.match(e.saved[0].sql, /app_package, speed, lead_ms, early_ms, timing_log, recording, lyric_line, word, reading_shown, reader, language, right_reading, report_id\) SELECT (\?\d+, ){26}\?27 WHERE /);
});

test("what timing adds that isn't what it should be is left out, and the rest is kept", () => {
  const odd = (extra) => readReport(JSON.stringify({ version: "2.22.3", song: { title: "Demo", artist: "Band", ...extra } }));
  assert.equal(odd({ appPackage: "not a package" }).appPackage, null);
  assert.equal(odd({ appPackage: "com.spotify.music" }).appPackage, "com.spotify.music");
  assert.equal(odd({ appPackage: 7 }).appPackage, null);
  assert.equal(odd({ speed: 1.100000023841858 }).speed, 1.1);
  assert.equal(odd({ speed: 0 }).speed, null);
  assert.equal(odd({ speed: 99 }).speed, null);
  assert.equal(odd({ speed: "1" }).speed, null);
  assert.equal(odd({ leadMs: 1.5 }).leadMs, null);
  assert.equal(odd({ leadMs: 25 * 60 * 60 * 1000 }).leadMs, null);
  assert.equal(odd({ earlyMs: -300 }).earlyMs, -300);
  assert.equal(odd({ log: "  " }).timingLog, null);
  assert.equal(odd({ log: { not: "text" } }).timingLog, null);
  // A log the app bounds is kept whole; a longer one is cut, not turned away.
  assert.equal(odd({ log: "x".repeat(8192) }).timingLog.length, 8192);
  assert.equal(odd({ log: "é".repeat(9000) }).timingLog.length, 8192);
});

test("a report about timing the size the app bounds it to is kept", async () => {
  const e = env();
  // 120 notes of 300 characters, cut to the 8000 the app sends, with the longest comment and 20 lines put in time.
  const log = Array.from({ length: 26 }, (_, i) => `${i}`.padEnd(299, "x")).join("\n").slice(0, 8000);
  const lines = Array.from({ length: 20 }, () => ({ line: "y".repeat(300), timedMs: 1, heardMs: 2 }));
  const big = { ...timing, comment: "c".repeat(2000), song: { ...timing.song, log, timing: lines } };
  assert.equal((await worker.fetch(post(big), e)).status, 204);
  assert.equal(e.saved[0].values[17], log);
});

/** A reading marked wrong, as the app sends it: nothing but the song, the word and how it read. Made-up words. */
const reading = {
  version: "2.25.0",
  android: "17 (37)",
  problem: "wrong_reading",
  song: { title: "Demo", artist: "Band", source: "lrclib" },
  reading: { line: "空の花 again", word: "花", shown: "か / ka", reader: "ipadic+unidic", language: "japanese", right: " はな " },
};

test("a reading marked wrong keeps the line, the word, the reading shown, what read it, the script and the right one", async () => {
  const e = env();
  assert.equal((await worker.fetch(post({ ...reading, extra: "dropped" }), e)).status, 204);
  const values = e.saved[0].values;
  assert.deepEqual(values.slice(0, 4), ["2.25.0", "17 (37)", "Demo", "Band"]);
  assert.equal(values[9], "lrclib");
  assert.equal(values[12], "wrong_reading");
  assert.deepEqual(values.slice(19), ["空の花 again", "花", "か / ka", "ipadic+unidic", "japanese", "はな", null]);
});

test("a reading marked wrong needs a song, a word and the reading shown; the right one may be left out", async () => {
  const e = env();
  const send = (body) => worker.fetch(post(body), e).then((it) => it.status);
  assert.equal(await send({ ...reading, song: undefined }), 400);
  assert.equal(await send({ ...reading, reading: undefined }), 400);
  assert.equal(await send({ ...reading, reading: ["花"] }), 400);
  assert.equal(await send({ ...reading, reading: { ...reading.reading, word: " " } }), 400);
  assert.equal(await send({ ...reading, reading: { ...reading.reading, shown: 3 } }), 400);
  assert.equal(await send({ ...reading, reading: { ...reading.reading, right: undefined } }), 204);
  assert.equal(e.saved[0].values[24], null);
});

test("what a wrong reading has that isn't what it should be is left out or cut", () => {
  const odd = (extra) => readReport(JSON.stringify({ ...reading, reading: { ...reading.reading, ...extra } }));
  assert.equal(odd({ reader: "ipadic; drop table" }).reader, null);
  assert.equal(odd({ reader: "unidic" }).reader, "unidic");
  assert.equal(odd({ reader: "whisper" }).reader, "whisper");
  assert.equal(odd({ reader: "ipadic+" }).reader, null);
  assert.equal(odd({ language: "Japanese" }).language, null);
  assert.equal(odd({ language: "x".repeat(21) }).language, "x".repeat(20));
  assert.equal(odd({ word: "w".repeat(150) }).word.length, 100);
  assert.equal(odd({ shown: "s".repeat(400) }).shown.length, 300);
  assert.equal(odd({ line: "l".repeat(400) }).line.length, 300);
  assert.equal(odd({ right: "r".repeat(150) }).right.length, 100);
});

test("a reading sent with another problem, or none, is no wrong reading", () => {
  const other = readReport(JSON.stringify({ ...reading, problem: "no_lyrics" }));
  assert.equal(other.problem, "no_lyrics");
  assert.equal(other.word, null);
  assert.equal(readReport(JSON.stringify({ ...reading, problem: undefined })).word, null);
});

/** A song's timing an earlier version kept, as the app sends it: only what the app kept, every line it had. */
const kept = {
  version: "2.24.0",
  android: "15 (35)",
  problem: "kept_timing",
  song: {
    title: "Demo", artist: "Band", sung: true, recording: "SPOTIFY:abc123", lengthMs: 220937,
    timing: Array.from({ length: 300 }, (_, i) => ({ timedMs: i * 1000, heardMs: i * 1000 - 250 })),
  },
};

test("a song's timing kept from an earlier version is kept, with its recording and every line", async () => {
  const e = env();
  assert.equal((await worker.fetch(post(kept), e)).status, 204);
  const values = e.saved[0].values;
  assert.equal(values[12], "kept_timing");
  assert.equal(values[7], 1);
  assert.equal(values[8], 220937);
  assert.equal(values[18], "SPOTIFY:abc123");
  assert.equal(JSON.parse(values[10]).length, 300);
  // Lines with no words: the key and the points were all it kept.
  assert.deepEqual(JSON.parse(values[10])[0], { line: null, timedMs: 0, heardMs: -250 });
});

test("a recording that isn't text is left out, and a long one is cut", () => {
  const odd = (recording) => readReport(JSON.stringify({ ...kept, song: { ...kept.song, recording } })).recording;
  assert.equal(odd(7), null);
  assert.equal(odd("  "), null);
  assert.equal(odd("r".repeat(500)).length, 200);
});

test("a report is only taken as JSON, as every version of the app sends it", async () => {
  const e = env();
  const as = (type) => worker.fetch(post(song, { headers: type === undefined ? {} : { "Content-Type": type } }), e).then((it) => it.status);
  // A web page can make a browser send these to anyone without asking first.
  for (const type of ["text/plain", "text/plain;charset=UTF-8", "application/x-www-form-urlencoded", "multipart/form-data; boundary=x"]) {
    assert.equal(await as(type), 415, type);
  }
  for (const type of ["application/jsonp", "application/json, text/plain", "application/json; charset=utf-16", "application/json; charset=utf-8; x=y", "application/json-seq", "text/json", ""]) {
    assert.equal(await as(type), 415, type);
  }
  // With no type at all.
  const none = new Request("https://report.crosstune.cc/reports", { method: "POST", headers: { "CF-Connecting-IP": "203.0.113.7" }, body: new TextEncoder().encode(JSON.stringify(song)) });
  assert.equal(none.headers.get("Content-Type"), null);
  assert.equal((await worker.fetch(none, e)).status, 415);
  // Turned away before it's counted against the sender.
  assert.deepEqual(e.keys, []);
  assert.equal(e.saved.length, 0);
  for (const type of ["application/json; charset=utf-8", "application/json", "Application/JSON;charset=UTF-8", "application/json ; charset=utf-8"]) {
    assert.equal(await as(type), 204, type);
  }
  assert.equal(e.saved.length, 4);
});

test("an IPv6 sender is counted by its /64, and an IPv4 one by its whole address", async () => {
  const e = env();
  for (const address of ["2001:db8::1", "2001:db8::2", "2001:DB8::3", "198.51.100.1", "::ffff:198.51.100.1"]) {
    await worker.fetch(post(song, { headers: { "CF-Connecting-IP": address } }), e);
  }
  assert.deepEqual(e.keys, ["2001:db8:0:0::/64", "2001:db8:0:0::/64", "2001:db8:0:0::/64", "198.51.100.1", "198.51.100.1"]);
});

/**
 * D1 as the Worker sees it, on a real SQLite database with the table in schema.sql and what limits.sql adds. When
 * [slow], each statement waits for the next turn of the event loop before it runs, and its answer for the one after,
 * as one to D1 waits on the network: reports sent at once then run their statements in between each other's.
 */
function realEnv({ slow = false, failing = () => false, clock = false } = {}) {
  const db = new DatabaseSync(":memory:");
  for (const file of ["schema.sql", "limits.sql"]) db.exec(readFileSync(new URL(`./${file}`, import.meta.url), "utf8"));
  const statements = [];
  const execute = (sql, values) => {
    if (failing(sql)) throw new Error("D1_ERROR: a made-up failure");
    statements.push({ sql, values });
    // The retention replay puts SQLite's clock on the same day as the Worker's. SQLite still does the date math.
    const prepared = db.prepare(clock ? sql.replaceAll("'now'", `'${new Date().toISOString().slice(0, 19).replace("T", " ")}'`) : sql);
    if (prepared.columns().length > 0) return { results: prepared.all(...values), meta: { changes: 0 } };
    return { results: [], meta: { changes: Number(prepared.run(...values).changes) } };
  };
  return {
    db,
    statements,
    NETWORK_KEY: "made-up-key",
    DB: d1(execute, {
      away: () => (slow ? new Promise(setImmediate) : null),
      begin: () => db.exec("BEGIN"),
      commit: () => db.exec("COMMIT"),
      rollback: () => db.exec("ROLLBACK"),
    }),
    LIMIT: { limit: async () => ({ success: true }) },
  };
}

/**
 * [count] made-up reports about [problem] put in the table as if they came in [ago] ("-1 days"), counted as the
 * Worker's are, each with a comment of [size] characters.
 */
function fill(e, count, ago = "+0 seconds", problem = null, size = 0, now = "now") {
  e.db.prepare(
    "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < ?) INSERT INTO reports (version, at, problem, comment) SELECT 'made-up', datetime(?, ?), ?, nullif(substr(hex(zeroblob(?)), 1, ?), '') FROM n"
  ).run(count, now, ago, problem, Math.ceil(size / 2), size);
}

const MB = 1_000_000;
const today = () => new Date().toISOString().slice(0, 10);
const yesterday = () => new Date(Date.now() - 86400000).toISOString().slice(0, 10);
const rows = (e) => Number(e.db.prepare("SELECT COUNT(*) AS n FROM reports").get().n);
const counted = (e, key) => e.db.prepare("SELECT n FROM report_counts WHERE key = ?").get(key)?.n ?? 0;
const bytes = (e, kind) => counted(e, `bytes:${kind}`);
const extraBytes = (e, kind, day = today()) => e.db.prepare("SELECT extra_bytes FROM report_counts WHERE key = ?").get(`${day}:${kind}`)?.extra_bytes ?? 0;
const refusals = (e) => Object.fromEntries(e.db.prepare("SELECT why, n FROM refusals").all().map((it) => [it.why, it.n]));
const networkDays = (e) => Number(e.db.prepare("SELECT count(*) AS n FROM network_days").get().n);
/**
 * Every count the Worker asks, as limits.sql keeps them, and as it takes them again from the table: the bytes of each
 * kind, today's and yesterday's. Older days wait for the daily clear-out.
 */
const ASKED = "(n != 0 OR extra_bytes != 0) AND (key LIKE 'bytes:%' OR key >= date('now', '-1 day'))";
const counts = (e) => e.db.prepare(`SELECT key, n, extra_bytes FROM report_counts WHERE ${ASKED} ORDER BY key`).all().map((it) => `${it.key}=${it.n}+${it.extra_bytes}`);
const recounted = (e) => {
  const copy = new DatabaseSync(":memory:");
  copy.exec(readFileSync(new URL("./schema.sql", import.meta.url), "utf8"));
  const columns = e.db.prepare("SELECT name FROM pragma_table_info('reports')").all().map((it) => it.name).join(", ");
  const insert = copy.prepare(`INSERT INTO reports (${columns}) VALUES (${columns.split(", ").map(() => "?").join(", ")})`);
  for (const row of e.db.prepare(`SELECT ${columns} FROM reports`).all()) insert.run(...Object.values(row));
  copy.exec(readFileSync(new URL("./limits.sql", import.meta.url), "utf8"));
  return counts({ db: copy });
};
/** As if the table held [held] bytes of [kind]. */
const hold = (e, kind, held) => e.db.prepare("INSERT INTO report_counts (key, n) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET n = excluded.n").run(`bytes:${kind}`, held);

/** A report sent from [address], so each comes from a network of its own unless a test says otherwise. */
const from = (address, body = song, headers = {}) => post(body, { headers: { "CF-Connecting-IP": address, ...headers } });
let networks = 0;
const anotherNetwork = () => `198.${51 + Math.floor(++networks / 250)}.${networks % 250}.1`;

const found = { version: "2.25.0", problem: "no_lyrics", song: { title: "Demo", artist: "Band" } };
const keptTiming = { version: "2.25.0", problem: "kept_timing", song: { title: "Demo", artist: "Band" } };

test("each kind has its own share of the day: 500 a person sends, 2500 the app finds, 3000 timings kept from before", async () => {
  const e = realEnv();
  fill(e, 499);
  fill(e, 2500, "+0 seconds", "no_lyrics");
  fill(e, 2999, "+0 seconds", "kept_timing");
  assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 204);
  const refused = await worker.fetch(from(anotherNetwork()), e);
  assert.equal(refused.status, 429);
  assert.equal(refused.headers.get("X-Crosstune-Refused"), "full");
  // Even one the old address counted and passed on.
  const passedOn = { ...e, FORWARD_KEY: "made-up-key" };
  assert.equal((await worker.fetch(from("203.0.113.7", song, { "X-Crosstune-Passed-On": "made-up-key", "X-Crosstune-Sender": "192.0.2.1" }), passedOn)).status, 429);
  // The app's finds are full too, and the timings kept from before have one place left.
  assert.equal((await worker.fetch(from(anotherNetwork(), found), e)).status, 429);
  assert.equal((await worker.fetch(from(anotherNetwork(), keptTiming), e)).status, 204);
  assert.equal((await worker.fetch(from(anotherNetwork(), keptTiming), e)).status, 429);
  assert.equal(rows(e), 6000);
  assert.deepEqual(refusals(e), { "day_full:user": 2, "day_full:found": 1, "day_full:kept": 1 });
});

test("a flood of what the app finds leaves the day's room for what people send", async () => {
  const e = realEnv();
  fill(e, 2500, "+0 seconds", "no_lyrics");
  fill(e, 3000, "+0 seconds", "kept_timing");
  assert.equal((await worker.fetch(from(anotherNetwork(), found), e)).status, 429);
  for (let i = 0; i < 20; i++) assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 204);
});

test("reports from another day don't count against today's", async () => {
  const e = realEnv();
  fill(e, 600, "-1 days");
  assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 204);
  assert.equal(rows(e), 601);
});

test("the table holds at most 50 MB of what people send, counted to the byte, and the daily clear-out makes room again", async () => {
  const e = realEnv();
  // The biggest reports there are, half of them past the days a report is kept: about 48 kB each.
  fill(e, 1, "-200 days", null, 48 * 1024);
  const biggest = bytes(e, "user");
  const most = Math.floor((50 * MB - 4000) / biggest);
  fill(e, Math.floor(most / 2) - 1, "-200 days", null, 48 * 1024);
  fill(e, most - Math.floor(most / 2), "-30 days", null, 48 * 1024);
  assert.equal(bytes(e, "user"), most * biggest);
  let sent = 0;
  let answer;
  while ((answer = await worker.fetch(from(anotherNetwork()), e)).status === 204) sent++;
  assert.equal(answer.headers.get("X-Crosstune-Refused"), "full");
  assert.ok(sent > 0);
  // The last report that would still fit went in. The next would put it over 50 MB.
  const held = bytes(e, "user");
  assert.ok(held <= 50 * MB && held + (held - most * biggest) / sent > 50 * MB, String(held));
  assert.deepEqual(refusals(e), { "kept_full:user": 1 });
  // The other kinds have their own.
  assert.equal((await worker.fetch(from(anotherNetwork(), found), e)).status, 204);
  await worker.scheduled({}, e);
  assert.equal(rows(e), most - Math.floor(most / 2) + sent + 1);
  assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 204);
  assert.deepEqual(counts(e), recounted(e));
});

test("the app's finds and the timings kept from before hold 150 MB each of the table", async () => {
  for (const [body, kind] of [[found, "found"], [keptTiming, "kept"]]) {
    const e = realEnv();
    hold(e, kind, 150 * MB - 1);
    assert.equal((await worker.fetch(from(anotherNetwork(), body), e)).status, 429);
    const size = 64 + 19 + body.version.length + body.problem.length + body.song.title.length + body.song.artist.length;
    hold(e, kind, 150 * MB - size);
    assert.equal((await worker.fetch(from(anotherNetwork(), body), e)).status, 204, kind);
    assert.equal(bytes(e, kind), 150 * MB);
    const refused = await worker.fetch(from(anotherNetwork(), body), e);
    assert.equal(refused.headers.get("X-Crosstune-Refused"), "full", kind);
    assert.deepEqual(refusals(e), { [`kept_full:${kind}`]: 2 });
    // What people send has its own.
    assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 204, kind);
  }
});

test("what's counted is what the reports take in the database, so the shares, 350 MB in all, fit in D1's 500 MB", () => {
  // Reports like the real ones, about 500 bytes, and the biggest the Worker takes.
  for (const [count, size] of [[20000, 400], [400, 48 * 1024]]) {
    const e = realEnv();
    fill(e, count, "+0 seconds", "no_lyrics", size);
    const pages = Number(e.db.prepare("PRAGMA page_count").get().page_count) * Number(e.db.prepare("PRAGMA page_size").get().page_size);
    const ratio = pages / bytes(e, "found");
    assert.ok(ratio > 0.9 && ratio < 1.1, `${count} reports of ${size}: ${ratio}`);
    assert.ok(350 * MB * ratio < 500 * MB);
  }
});

test("reports just over half a SQLite page mixed with tiny reports cannot borrow unused bytes", async () => {
  const e = realEnv();
  // Two of the larger rows won't fit on a 4096-byte page. Letting small reports buy more of them can take
  // over 500 MB on disk in 182 days even when the values themselves add up to less than 350 MB.
  const large = 2110;
  const days = 3;
  for (const { kind, problem, places, daily, ordinary } of shares) {
    const most = Math.floor((daily - places * ordinary) / (large - ordinary));
    const bare = 64 + 19 + "made-up".length + (problem?.length ?? 0);
    for (let i = 0; i < days; i++) {
      fill(e, most, `-${i} day`, problem, large - bare);
      fill(e, places - most - 1, `-${i} day`, problem, 110 - bare);
    }
    assert.equal(extraBytes(e, kind), most * (large - ordinary));
    assert.equal((await worker.fetch(from(anotherNetwork(), sized(problem, large)), e)).status, 429);
    assert.equal((await worker.fetch(from(anotherNetwork(), sized(problem, ordinary)), e)).status, 204);
  }
  const pages = e.db.prepare("PRAGMA page_count").get().page_count;
  const size = e.db.prepare("PRAGMA page_size").get().page_size;
  assert.ok(pages * size * 182 / days < 500 * MB);
  e.db.close();
});

test("reports deleted by hand make room at once: the counts are exact", async () => {
  const e = realEnv();
  fill(e, 1050, "-30 days", null, 48 * 1024);
  fill(e, 499);
  assert.ok(bytes(e, "user") >= 50 * MB);
  assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 429);
  e.db.prepare("DELETE FROM reports WHERE id <= 100").run();
  assert.ok(bytes(e, "user") < 50 * MB);
  assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 204);
  // And the day's too: with that one, 500 came in today.
  assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 429);
  e.db.prepare("DELETE FROM reports WHERE id IN (SELECT id FROM reports ORDER BY id DESC LIMIT 1)").run();
  assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 204);
  assert.equal(counted(e, `${today()}:user`), 500);
  assert.deepEqual(counts(e), recounted(e));
});

test("a report's day, kind or size changed by hand moves its counts", () => {
  const e = realEnv();
  fill(e, 2);
  const one = bytes(e, "user") / 2;
  e.db.exec("UPDATE reports SET at = datetime('now', '-1 days') WHERE id = 1");
  assert.equal(counted(e, `${today()}:user`), 1);
  assert.equal(counted(e, `${yesterday()}:user`), 1);
  e.db.exec("UPDATE reports SET problem = 'no_lyrics' WHERE id = 1");
  assert.equal(bytes(e, "user"), one);
  assert.equal(bytes(e, "found"), one + "no_lyrics".length);
  assert.equal(counted(e, `${yesterday()}:user`), 0);
  assert.equal(counted(e, `${yesterday()}:found`), 1);
  // Another column changes only the size.
  e.db.exec("UPDATE reports SET title = 'Made Up' WHERE id = 2");
  assert.equal(bytes(e, "user"), one + "Made Up".length);
  assert.deepEqual(counts(e), recounted(e));
});

test("a large report edited or deleted by hand moves both its bytes and its day's extra bytes", () => {
  const e = realEnv();
  fill(e, 1, "+0 seconds", null, 2000);
  assert.equal(extraBytes(e, "user"), bytes(e, "user") - 250);
  e.db.exec("UPDATE reports SET at = datetime('now', '-1 day'), problem = 'kept_timing', title = '夜'");
  assert.equal(extraBytes(e, "user"), 0);
  assert.equal(extraBytes(e, "kept", yesterday()), bytes(e, "kept") - 200);
  assert.deepEqual(counts(e), recounted(e));
  e.db.exec("UPDATE reports SET comment = NULL");
  assert.equal(extraBytes(e, "kept", yesterday()), 0);
  e.db.exec("UPDATE reports SET problem = 'sung_off', timing_log = '🎶' || hex(zeroblob(1000))");
  assert.equal(extraBytes(e, "found", yesterday()), bytes(e, "found") - 250);
  e.db.exec("DELETE FROM reports");
  assert.deepEqual(counts(e), []);
});

test("the table's kinds are the Worker's, for every problem", () => {
  const e = realEnv();
  const problems = [null, "wrong_reading", "no_lyrics", "no_timing", "timed_by_hand", "sung_off", "no_chords", "kept_timing", "made_up"];
  for (const problem of problems) {
    const before = counted(e, `${today()}:${kindOf(problem)}`);
    fill(e, 1, "+0 seconds", problem);
    assert.equal(counted(e, `${today()}:${kindOf(problem)}`), before + 1, String(problem));
  }
  assert.deepEqual([...new Set(problems.map(kindOf))].sort(), ["found", "kept", "user"]);
  assert.deepEqual(counts(e), recounted(e));
});

test("limits.sql takes the counts from the table, and running it again changes nothing", () => {
  const e = realEnv();
  fill(e, 1, "-2 days", "kept_timing", 800);
  fill(e, 3, "-1 days");
  fill(e, 2, "+0 seconds", "no_lyrics");
  const right = counts(e);
  e.db.exec("INSERT INTO report_counts (key, n) VALUES ('bytes:made-up', 5)");
  assert.equal(e.db.prepare("SELECT extra_bytes FROM report_counts WHERE key = 'bytes:made-up'").get().extra_bytes, 0);
  e.db.exec("UPDATE report_counts SET n = 77, extra_bytes = 77");
  const sql = readFileSync(new URL("./limits.sql", import.meta.url), "utf8");
  e.db.exec(sql);
  e.db.exec(sql);
  assert.deepEqual(counts(e), right);
  assert.equal(counted(e, `${yesterday()}:user`), 3);
  assert.equal(counted(e, `${today()}:found`), 2);
  assert.equal(counted(e, "bytes:made-up"), 0);
  assert.equal(e.db.prepare("SELECT extra_bytes FROM report_counts WHERE key = date('now', '-2 days') || ':kept'").get().extra_bytes, 0);
  assert.equal(rows(e), 6);
  // The counts are set over what's there, never deleted and made again, so no statement can meet a row it made.
  assert.ok(!/DELETE FROM report_counts/i.test(sql));
  assert.match(sql, /ON CONFLICT \(key\) DO UPDATE SET n = excluded\.n/);
});

test("one network sends 10 reports a person sends a day, 70 the app finds and 200 timings kept from before", async () => {
  // Room for 3 phones on one home's or carrier's network on their busiest day: one phone sent 3 of its own, and found
  // 22 problems, in a day.
  const e = realEnv();
  const send = (address, body = song) => worker.fetch(from(address, body), e);
  // Anywhere in one /24, or one /48: one network.
  for (let i = 0; i < 10; i++) assert.equal((await send(`203.0.113.${i}`)).status, 204, `report ${i}`);
  const refused = await send("203.0.113.200");
  assert.equal(refused.status, 429);
  assert.equal(refused.headers.get("X-Crosstune-Refused"), "network");
  // Each kind is counted apart, so one can't use another's room.
  for (let i = 0; i < 70; i++) assert.equal((await send(`203.0.113.${i}`, found)).status, 204, `found ${i}`);
  assert.equal((await send("203.0.113.9", found)).status, 429);
  for (let i = 0; i < 200; i++) assert.equal((await send(`203.0.113.${i}`, keptTiming)).status, 204, `kept ${i}`);
  assert.equal((await send("203.0.113.9", keptTiming)).status, 429);
  for (let i = 0; i < 10; i++) assert.equal((await send(`2001:db8:a:${i}::1`)).status, 204);
  assert.equal((await send("2001:db8:a:ffff::1")).status, 429);
  // Other networks aren't touched, in the same IPv6 provider's /32 too.
  assert.equal((await send("203.0.114.1")).status, 204);
  assert.equal((await send("2001:db8:b::1")).status, 204);
  assert.equal(rows(e), 292);
  assert.deepEqual(refusals(e), { "network:user": 2, "network:found": 1, "network:kept": 1 });
});

test("a 4th phone at the real peak on one network is turned away, behind one IPv4 /24 or one IPv6 /48 (Issue #958)", async () => {
  // The busiest phone seen sent 3 reports of its own and found 22 problems in a day. A carrier's CGNAT puts many phones
  // behind one /24; on IPv6 each phone has a /64 of its own, but many can share one /48.
  for (const phone of [(i) => `203.0.113.${10 + i}`, (i) => `2001:db8:a:${i}::1`]) {
    const e = realEnv();
    const turned = [];
    for (let i = 0; i < 4; i++) {
      for (const [body, count] of [[song, 3], [found, 22]]) {
        for (let j = 0; j < count; j++) if ((await worker.fetch(from(phone(i), body), e)).status !== 204) turned.push(`phone ${i + 1} ${kindOf(body.problem)}`);
      }
    }
    // 3 phones fit: 9 and 66. The 4th has 1 of its own and 4 found kept, of 3 and 22.
    assert.deepEqual(Object.entries(Object.groupBy(turned, (it) => it)).map(([it, all]) => `${it} x${all.length}`), ["phone 4 user x2", "phone 4 found x18"]);
    assert.deepEqual(refusals(e), { "network:user": 2, "network:found": 18 });
  }
});

test("reports sent at once from one network keep exactly its day's", async () => {
  const e = realEnv({ slow: true });
  const answers = await Promise.all(Array.from({ length: 60 }, (_, i) => worker.fetch(from(`203.0.113.${i}`), e)));
  assert.equal(answers.filter((it) => it.status === 204).length, 10);
  assert.ok(answers.filter((it) => it.status === 429).every((it) => it.headers.get("X-Crosstune-Refused") === "network"));
  // Every report read room before any was kept, so the batch's own guard kept the network to its day.
  assert.ok(e.statements.slice(0, 60).every((it) => it.sql.startsWith("SELECT")));
  assert.equal(rows(e), 10);
  assert.deepEqual(e.db.prepare("SELECT n FROM network_days").all().map((it) => it.n), [10]);
});

test("reports that race for the day's last place leave no network's count behind", async () => {
  const e = realEnv({ slow: true });
  fill(e, 499);
  const before = changed(e);
  const answers = await Promise.all(Array.from({ length: 60 }, () => worker.fetch(from(anotherNetwork()), e)));
  assert.equal(answers.filter((it) => it.status === 204).length, 1);
  assert.ok(answers.filter((it) => it.status === 429).every((it) => it.headers.get("X-Crosstune-Refused") === "full"));
  assert.equal(rows(e), 500);
  // A network is counted in the same transaction as its report, only when the report went in.
  assert.equal(networkDays(e), 1);
  assert.deepEqual(refusals(e), { "day_full:user": 59 });
  // The one kept: itself, two counts and its network. Each turned away: its refusal only.
  assert.equal(changed(e) - before, 4 + 59);
});

test("reports that race for the table's last bytes are turned away for the table, not the day", async () => {
  const e = realEnv({ slow: true });
  hold(e, "user", 50 * MB - 200);
  const answers = await Promise.all(Array.from({ length: 60 }, () => worker.fetch(from(anotherNetwork(), sized(null, 200)), e)));
  assert.equal(answers.filter((it) => it.status === 204).length, 1);
  assert.ok(answers.filter((it) => it.status === 429).every((it) => it.headers.get("X-Crosstune-Refused") === "full"));
  assert.equal(networkDays(e), 1);
  assert.equal(bytes(e, "user"), 50 * MB);
  assert.deepEqual(refusals(e), { "kept_full:user": 59 });
});

test("a report that can't be kept leaves no network's count, and a count that can't be written leaves no report", async () => {
  // D1 fails a statement: the batch is one transaction, so the report, its counts and its network's go together.
  for (const failing of ["INSERT INTO reports ", "INSERT INTO network_days "]) {
    const e = realEnv({ failing: (sql) => sql.startsWith(failing) });
    await assert.rejects(worker.fetch(from("203.0.113.7"), e), /made-up failure/);
    assert.equal(rows(e), 0);
    assert.equal(networkDays(e), 0);
    assert.deepEqual(counts(e), []);
  }
});

test("a network that sent its day's is free again the next day, before the daily clear-out", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2030-01-01T23:00:00Z") });
  const e = realEnv();
  const send = () => worker.fetch(from("203.0.113.7"), e);
  for (let i = 0; i < 10; i++) assert.equal((await send()).status, 204);
  assert.equal((await send()).headers.get("X-Crosstune-Refused"), "network");
  t.mock.timers.setTime(Date.parse("2030-01-02T00:00:01Z"));
  assert.equal((await send()).status, 204);
  // Yesterday's count is still there: the next day's key is another one.
  assert.deepEqual(e.db.prepare("SELECT day, n FROM network_days ORDER BY day").all().map((it) => `${it.day}=${it.n}`), ["2030-01-01=10", "2030-01-02=1"]);
});

test("a report's day is the Worker's one clock: when it came in, its day's share, its network's day and its refusal", async (t) => {
  // A second before midnight on the Worker's clock, whatever D1's says: none of them may fall on the next day.
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2030-01-01T23:59:59.999Z") });
  const e = realEnv();
  assert.equal((await worker.fetch(from("203.0.113.7"), e)).status, 204);
  assert.deepEqual({ ...e.db.prepare("SELECT at FROM reports").get() }, { at: "2030-01-01 23:59:59" });
  assert.equal(counted(e, "2030-01-01:user"), 1);
  assert.deepEqual(e.db.prepare("SELECT day FROM network_days").all().map((it) => it.day), ["2030-01-01"]);
  e.db.prepare("UPDATE report_counts SET n = 500 WHERE key = '2030-01-01:user'").run();
  assert.equal((await worker.fetch(from("203.0.114.7"), e)).headers.get("X-Crosstune-Refused"), "full");
  assert.deepEqual(e.db.prepare("SELECT day, why, n FROM refusals").all().map((it) => ({ ...it })), [{ day: "2030-01-01", why: "day_full:user", n: 1 }]);
});

test("a network that sent its day's is turned away by the first read: its refusal is all that's written", async () => {
  const e = realEnv();
  for (let i = 0; i < 10; i++) await worker.fetch(from("203.0.113.7"), e);
  const from10 = e.statements.length;
  assert.equal((await worker.fetch(from("203.0.113.8"), e)).headers.get("X-Crosstune-Refused"), "network");
  assert.deepEqual(e.statements.slice(from10).map((it) => it.sql.split(" ").slice(0, 3).join(" ")), ["SELECT CASE WHEN", "INSERT INTO refusals"]);
});

test("a phone sending the timings it kept from before leaves room for a problem it finds live", async () => {
  // v2.25.0 sends what it owes at each start, 4 a minute, until one is turned away; a problem found meanwhile goes
  // at once, and only once (Issue #964).
  const e = realEnv();
  const send = (body) => worker.fetch(from("203.0.113.7", body), e);
  let sent = 0;
  while ((await send(keptTiming)).status === 204) sent++;
  assert.equal(sent, 200);
  assert.equal((await send(found)).status, 204);
  assert.equal((await send(song)).status, 204);
});

/**
 * Fills a kind's share of the day as someone with as many networks as they like would: a new one when one is turned
 * away, until one that sent none yet is turned away as full. How many it took.
 */
async function flood(e, body) {
  let network = anotherNetwork();
  const used = new Set();
  for (;;) {
    const answer = await worker.fetch(from(network, body), e);
    if (answer.status === 204) {
      used.add(network);
      continue;
    }
    if (!used.has(network) && answer.headers.get("X-Crosstune-Refused") === "full") return used.size;
    network = anotherNetwork();
  }
}

test("filling a kind's day takes 275, 36 or 15 networks", async () => {
  // What people send: 25 networks of 10 for the first half, then 250 more of one each for the half kept for a
  // network's first. The others, the share over a network's day: 2500/70 and 3000/200.
  assert.equal(await flood(realEnv(), song), 275);
  assert.equal(await flood(realEnv(), found), 36);
  assert.equal(await flood(realEnv(), keptTiming), 15);
});

/** The biggest report of [problem] the Worker takes, near 48 KiB, in letters of 3 and 4 bytes: what a flood sends. */
function biggest(problem) {
  const body = { version: "2.25.0", problem, comment: "😀".repeat(2000), song: { title: "日".repeat(300), artist: "日".repeat(300), log: "日".repeat(8192), timing: [] } };
  while (new TextEncoder().encode(JSON.stringify(body)).length < 48 * 1024 - 400) body.song.timing.push({ line: "日".repeat(100), timedMs: 1, heardMs: 2 });
  return body;
}

const shares = [
  { kind: "user", problem: null, places: 500, ordinary: 250, daily: 250000, table: 50 * MB, large: 2 },
  { kind: "found", problem: "no_lyrics", places: 2500, ordinary: 250, daily: 750000, table: 150 * MB, large: 2 },
  { kind: "kept", problem: "kept_timing", places: 3000, ordinary: 200, daily: 750000, table: 150 * MB, large: 3 },
];

/** A report that takes exactly [size] bytes in the table, including the row, timestamp, version and both copies of its id. */
function sized(problem, size, id) {
  const body = { version: "v", problem, id };
  let left = size - 64 - 19 - 1 - (problem?.length ?? 0) - 2 * (id?.length ?? 0);
  if (left > 2000) {
    left -= 2;
    body.song = { title: "T", artist: "A", log: "😀".repeat(Math.floor(left / 4)) };
    left %= 4;
  }
  return { ...body, comment: "x".repeat(left) };
}

/** Five existing reports that together take [extra] bytes over their ordinary places. */
function spend(e, { problem, ordinary }, extra) {
  const comment = ordinary - 64 - 19 - "made-up".length - (problem?.length ?? 0);
  const each = Math.floor(extra / 5);
  fill(e, 4, "+0 seconds", problem, comment + each);
  fill(e, 1, "+0 seconds", problem, comment + extra - 4 * each);
}

/** Exactly 48 KiB in transit. The stored JSON spells out the numbers and adds "line":null to every point. */
function expanded(problem, id = ID) {
  const body = withId({ version: "v", problem, comment: "", song: {
    title: "T", artist: "A", log: "😀".repeat(8192),
    timing: Array.from({ length: 300 }, () => ({ timedMs: 10000000, heardMs: 10000000 })),
  } }, id);
  const data = JSON.stringify(body).replaceAll("10000000", "1e7");
  const room = 48 * 1024 - Buffer.byteLength(data);
  return data.replace('"comment":""', `"comment":"${"😀".repeat(Math.floor(room / 4))}${"x".repeat(room % 4)}"`);
}

test("admission measures the normalized row as SQLite stores it, even when it grows past 48 KiB", async () => {
  const speeds = [0.001, 1, 1.1, 15.99, 16].map((speed) => withId({ ...timing, song: { ...timing.song, speed } }));
  for (const body of [song, withId(reading), withId(kept), ...speeds, ...shares.map(({ problem }) => expanded(problem))]) {
    const e = realEnv();
    const data = typeof body === "string" ? body : JSON.stringify(body);
    const { kind, ordinary } = shares.find(({ kind }) => kind === kindOf(JSON.parse(data).problem));
    assert.equal((await worker.fetch(from(anotherNetwork(), data), e)).status, 204);
    const size = bytes(e, kind);
    const insert = e.statements.find((it) => it.sql.startsWith("INSERT INTO reports "));
    assert.equal(insert.values.at(-1), size);
    assert.equal(extraBytes(e, kind), Math.max(0, size - ordinary));
    if (typeof body === "string") {
      assert.equal(Buffer.byteLength(data), 48 * 1024);
      assert.ok(size > 55000);
      const other = expanded(JSON.parse(data).problem, "1b4e28ba-2fa1-41d2-883f-0016d3cca427");
      assert.equal((await worker.fetch(from(anotherNetwork(), other), e)).status, 204);
      assert.equal(bytes(e, kind), 2 * size);
    }
    assert.deepEqual(counts(e), recounted(e));
    e.db.close();
  }
});

test("large timing reports from one network leave room for a first 48 KiB report and can retry at midnight", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2030-01-01T23:59:59Z") });
  const long = {
    ...timing, comment: "c".repeat(2000),
    song: { ...timing.song, log: "x".repeat(8000), timing: Array.from({ length: 20 }, () => ({ line: "x".repeat(300), timedMs: 1, heardMs: 2 })) },
  };
  for (const [body, number] of [[{ ...long, problem: null }, 3], [long, 3], [kept, 5]]) {
    const e = realEnv();
    const send = (i) => worker.fetch(from("203.0.113.7", withId(body, ID.slice(0, -1) + i)), e);
    for (let i = 0; i < number; i++) assert.equal((await send(i)).status, 204);
    assert.equal((await send(number)).status, 429);
    assert.equal((await worker.fetch(from("203.0.114.7", expanded(body.problem)), e)).status, 204);
    assert.equal((await send(0)).status, 204);
    assert.equal(rows(e), number + 1);
    t.mock.timers.setTime(Date.now() + 1000);
    assert.equal((await send(number)).status, 204);
    assert.equal(rows(e), number + 2);
    t.mock.timers.setTime(Date.now() + 86399000);
    e.db.close();
  }
});

test("every report field contributes the same bytes on insert, update, delete and recount", async () => {
  const e = realEnv();
  const body = withId({ ...reading, comment: "日", song: { ...timing.song, recording: "SPOTIFY:one" } });
  assert.equal((await worker.fetch(from(anotherNetwork(), body), e)).status, 204);
  const full = counts(e);
  assert.equal(extraBytes(e, "user"), bytes(e, "user") - 250);
  assert.deepEqual(full, recounted(e));
  e.db.exec("UPDATE reports SET at = at");
  assert.deepEqual(counts(e), full);
  e.db.exec("DELETE FROM reports");
  assert.deepEqual(counts(e), []);
  for (const { problem, kind, ordinary } of shares) {
    fill(e, 1, "+0 seconds", problem);
    fill(e, 1, "+0 seconds", problem, 1900);
    e.db.exec("UPDATE reports SET title = hex(zeroblob(1000))");
    assert.equal(extraBytes(e, kind), bytes(e, kind) - 2 * ordinary);
    e.db.exec("UPDATE reports SET title = NULL");
    assert.equal(extraBytes(e, kind), 64 + 19 + "made-up".length + (problem?.length ?? 0) + 1900 - ordinary);
    e.db.exec("DELETE FROM reports");
    assert.deepEqual(counts(e), []);
  }
});

test("after a flood of the biggest reports every day, each kind still takes the next day's reports (Issue #958)", async (t) => {
  const day = 86400000;
  const start = Date.parse("2030-01-01T04:17:00Z");
  t.mock.timers.enable({ apis: ["Date"], now: start });
  for (const { kind, problem, places, ordinary, daily, table, large } of shares) {
    const e = realEnv({ clock: true });
    // Leave the headroom for old reports in use throughout, even after they would have aged out.
    const old = table - 182 * daily;
    hold(e, kind, old);
    const big = biggest(problem);
    const send = (size) => worker.fetch(from(anotherNetwork(), sized(problem, size)), e);
    const comment = ordinary - 64 - 19 - "made-up".length - (problem?.length ?? 0);
    for (let i = 0; i < 184; i++) {
      // Start exactly at the clear-out. On every later day fill the day a second *before* it.
      const cron = start + i * day;
      t.mock.timers.setTime(i === 0 ? cron : cron - 1000);
      const before = bytes(e, kind);
      assert.equal((await send(ordinary)).status, 204, `${kind} day ${i}`);
      assert.equal(await flood(e, big), large, kind);
      assert.equal(counted(e, `${today()}:${kind}`), 1 + large);
      // Use the last extra byte, then all the ordinary places left. The final report goes through the Worker too.
      const left = places - 1 - large;
      const spare = daily - (bytes(e, kind) - before) - left * ordinary;
      assert.equal((await send(ordinary + spare)).status, 204);
      assert.equal((await send(ordinary + 1)).status, 429);
      fill(e, left - 2, "+0 seconds", problem, comment, new Date().toISOString());
      assert.equal((await send(ordinary)).status, 204);
      assert.equal(bytes(e, kind) - before, daily);
      assert.equal(counted(e, `${today()}:${kind}`), places);
      assert.ok(bytes(e, kind) <= table);
      if (i === 181) assert.equal(bytes(e, kind), table); // parts of 182 UTC dates at once
      t.mock.timers.setTime(cron);
      await worker.scheduled({}, e);
      if (i === 180) assert.equal(rows(e), 181 * places); // exactly 180 days old still stays
      if (i >= 181) assert.equal(rows(e), 180 * places);
      e.statements.length = 0;
    }
    assert.equal(e.db.prepare("SELECT count(*) AS n FROM refusals WHERE why LIKE 'kept_full:%'").get().n, 0);
    t.mock.timers.setTime(start + 365 * day);
    await worker.scheduled({}, e);
    assert.equal(rows(e), 0);
    assert.equal(bytes(e, kind), old);
    assert.equal((await send(ordinary)).status, 204);
    e.db.close();
  }
});

test("large reports leave ordinary places and half the extra bytes for networks' first reports", async () => {
  for (const share of shares) {
    const { kind, problem, places, ordinary, daily } = share;
    const extra = daily - places * ordinary;
    const e = realEnv();
    const send = (address, size) => worker.fetch(from(address, sized(problem, size)), e);
    spend(e, share, extra / 2 - 1);
    const one = "203.0.113.1";
    assert.equal((await send(one, 200)).status, 204);
    assert.equal((await send("203.0.113.2", ordinary + 1)).status, 204); // exactly half
    const start = e.statements.length;
    const refused = await send(one, ordinary + 1);
    assert.equal(refused.status, 429, kind);
    assert.equal(refused.headers.get("X-Crosstune-Refused"), "full");
    assert.deepEqual(e.statements.slice(start).map((it) => it.sql.split(" ")[0]), ["SELECT", "INSERT"]);
    assert.equal((await send(one, ordinary)).status, 204);
    assert.equal((await send("2001:db8:a:1::1", ordinary + 1)).status, 204);
    assert.equal((await send("2001:db8:a:2::1", ordinary + 1)).status, 429);
    spend(e, share, extra / 2 - 2);
    assert.equal((await send(anotherNetwork(), ordinary + 2)).status, 429);
    assert.equal((await send(anotherNetwork(), ordinary + 1)).status, 204); // last byte
    assert.equal((await send(one, ordinary)).status, 204); // a repeat that needs none of the reserved bytes
    assert.equal((await send(anotherNetwork(), 200)).status, 204);
    assert.equal((await send(anotherNetwork(), ordinary + 1)).status, 429); // tiny reports buy no extra bytes
    assert.deepEqual(refusals(e), { [`day_full:${kind}`]: 4 });
    assert.deepEqual(counts(e), recounted(e));
  }
});

test("a race for the last extra byte charges one network, and a stored retry pays nothing", async () => {
  for (const share of shares) {
    const { kind, problem, places, ordinary, daily } = share;
    const e = realEnv({ slow: true });
    spend(e, share, daily - places * ordinary - 1);
    const send = (i) => worker.fetch(from(anotherNetwork(), sized(problem, ordinary + 1, ID.slice(0, -2) + String(i).padStart(2, "0"))), e);
    const before = changed(e);
    const answers = await Promise.all(Array.from({ length: 20 }, (_, i) => send(i)));
    const winner = answers.findIndex((it) => it.status === 204);
    assert.ok(winner >= 0);
    assert.equal(answers.filter((it) => it.status === 429).length, 19);
    assert.ok(e.statements.filter((it) => it.sql.startsWith("INSERT INTO reports ")).length > 1);
    assert.equal((await send(winner)).status, 204);
    assert.equal(networkDays(e), 1);
    assert.equal(rows(e), 6);
    assert.equal(changed(e) - before, 4 + 19);
    assert.deepEqual(refusals(e), { [`day_full:${kind}`]: 19 });
  }
});

test("even with every extra byte spent, the last 250 ordinary user reports still go to firsts", async () => {
  const e = realEnv();
  spend(e, shares[0], 125000);
  fill(e, 244);
  const sender = "203.0.113.7";
  const send = (address) => worker.fetch(from(address, sized(null, 250)), e);
  assert.equal((await send(sender)).status, 204);
  assert.equal((await send(sender)).status, 429);
  for (let i = 0; i < 250; i++) assert.equal((await send(anotherNetwork())).status, 204);
  assert.equal((await send(anotherNetwork())).status, 429);
  assert.equal(rows(e), 500);
  assert.equal(networkDays(e), 251);
  assert.deepEqual(refusals(e), { "day_full:user": 2 });
});

test("a race on a shared network can spend only its first report from the second half of the extra bytes", async () => {
  for (const share of shares) {
    const { problem, places, ordinary, daily } = share;
    const e = realEnv({ slow: true });
    spend(e, share, (daily - places * ordinary) / 2);
    const answers = await Promise.all(Array.from({ length: 10 }, (_, i) => worker.fetch(from(`2001:db8:4:${i}::1`, sized(problem, ordinary + 1)), e)));
    assert.equal(answers.filter((it) => it.status === 204).length, 1);
    assert.equal(answers.filter((it) => it.status === 429).length, 9);
    assert.equal(networkDays(e), 1);
    assert.equal((await worker.fetch(from("2001:db8:5::1", sized(problem, ordinary + 1)), e)).status, 204);
  }
});

test("past half the day's share of what people send, only a network's first of the day is kept", async () => {
  const e = realEnv();
  const send = (address, body = song) => worker.fetch(from(address, body), e);
  // One network sends its first before the half.
  assert.equal((await send("192.0.2.1")).status, 204);
  fill(e, 248);
  // The 250th goes to a network that sent one already: the half isn't in yet.
  assert.equal((await send("192.0.2.2")).status, 204);
  // Past it, a network that sent one waits, said full, as the day is for it; one that sent none has its first kept.
  const waits = await send("192.0.2.3");
  assert.equal(waits.status, 429);
  assert.equal(waits.headers.get("X-Crosstune-Refused"), "full");
  assert.equal((await send("2001:db8:c::1")).status, 204);
  assert.equal((await send("2001:db8:c::2")).status, 429);
  assert.deepEqual(refusals(e), { "day_full:user": 2 });
  // What the app finds and the timings kept from before keep no such half.
  for (let i = 0; i < 3; i++) assert.equal((await send("192.0.2.1", found)).status, 204);
  fill(e, 2000, "+0 seconds", "no_lyrics");
  for (let i = 0; i < 3; i++) assert.equal((await send("192.0.2.1", found)).status, 204);
  // Each network's first still goes until the day is full, then none does.
  fill(e, 248);
  assert.equal((await send(anotherNetwork())).status, 204);
  assert.equal(counted(e, `${today()}:user`), 500);
  assert.equal((await send(anotherNetwork())).headers.get("X-Crosstune-Refused"), "full");
  assert.deepEqual(refusals(e), { "day_full:user": 3 });
});

test("reports sent at once from one network past the half keep exactly its first, and the rest write only their refusals", async () => {
  const e = realEnv({ slow: true });
  fill(e, 300);
  const before = changed(e);
  const answers = await Promise.all(Array.from({ length: 20 }, (_, i) => worker.fetch(from(`203.0.113.${i}`), e)));
  assert.equal(answers.filter((it) => it.status === 204).length, 1);
  assert.ok(answers.filter((it) => it.status === 429).every((it) => it.headers.get("X-Crosstune-Refused") === "full"));
  assert.equal(rows(e), 301);
  assert.deepEqual(e.db.prepare("SELECT n FROM network_days").all().map((it) => it.n), [1]);
  assert.deepEqual(refusals(e), { "day_full:user": 19 });
  // The one kept: itself, two counts and its network. Each turned away: its refusal only.
  assert.equal(changed(e) - before, 4 + 19);
  // Sent one after the other, the first read turns it away, before anything is written.
  const from1 = e.statements.length;
  assert.equal((await worker.fetch(from("203.0.113.99"), e)).status, 429);
  assert.deepEqual(e.statements.slice(from1).map((it) => it.sql.split(" ").slice(0, 3).join(" ")), ["SELECT CASE WHEN", "INSERT INTO refusals"]);
});

test("a network is counted under keys that keep no address and are other ones each day", async () => {
  const e = realEnv();
  await worker.fetch(from("203.0.113.7"), e);
  await worker.fetch(from("2001:db8:a::1"), e);
  const kept = e.db.prepare("SELECT key, day, n FROM network_days").all();
  assert.equal(kept.length, 2);
  for (const { key, day } of kept) {
    assert.match(key, /^[0-9a-f]{64}$/);
    assert.equal(day, today());
  }
  const day = "2026-11-11";
  const key = await networkDayKey("made-up-key", day, "user", "203.0.113.0/24");
  assert.notEqual(await networkDayKey("made-up-key", "2026-11-12", "user", "203.0.113.0/24"), key);
  assert.notEqual(await networkDayKey("another-made-up-key", day, "user", "203.0.113.0/24"), key);
  assert.notEqual(await networkDayKey("made-up-key", day, "found", "203.0.113.0/24"), key);
  assert.notEqual(await networkDayKey("made-up-key", day, "user", "203.0.114.0/24"), key);
  const stored = JSON.stringify(e.db.prepare("SELECT * FROM network_days").all());
  for (const said of ["203.0.113", "2001:db8"]) assert.ok(!stored.includes(said), said);
});

test("a report passed on by the old address counts against its sender's network; a sender said without the key isn't believed", async () => {
  const e = { ...realEnv(), FORWARD_KEY: "made-up-key" };
  const passed = (sender) => worker.fetch(from("198.18.0.1", song, { "X-Crosstune-Passed-On": "made-up-key", "X-Crosstune-Sender": sender }), e);
  for (let i = 0; i < 10; i++) assert.equal((await passed(`192.0.2.${i}`)).status, 204);
  assert.equal((await passed("192.0.2.99")).headers.get("X-Crosstune-Refused"), "network");
  assert.equal((await passed("192.0.3.1")).status, 204);
  // Naming the full network from a network of its own, without the key or with another: its own network is counted, and has room.
  for (const key of [{}, { "X-Crosstune-Passed-On": "another-made-up-key" }]) {
    const named = await worker.fetch(from(anotherNetwork(), song, { ...key, "X-Crosstune-Sender": "192.0.2.1" }), e);
    assert.equal(named.status, 204, JSON.stringify(key));
  }
  // And naming a network with room from the full one doesn't get its room.
  const lying = await worker.fetch(from("192.0.2.50", song, { "X-Crosstune-Sender": "192.0.9.9" }), e);
  assert.equal(lying.headers.get("X-Crosstune-Refused"), "network");
});

test("without NETWORK_KEY nothing is kept, the log says why, and the refusal is counted", async (t) => {
  const e = { ...realEnv(), NETWORK_KEY: undefined };
  const said = t.mock.method(console, "error", () => {});
  const refused = await worker.fetch(from("203.0.113.7"), e);
  assert.equal(refused.status, 503);
  assert.equal(refused.headers.get("X-Crosstune-Refused"), "no_key");
  assert.equal(rows(e), 0);
  assert.match(said.mock.calls[0].arguments[0], /NETWORK_KEY/);
  assert.deepEqual(refusals(e), { no_key: 1 });
  // A report that isn't one is still a 400, and costs no count.
  assert.equal((await worker.fetch(from("203.0.113.7", "not json"), e)).status, 400);
  assert.deepEqual(refusals(e), { no_key: 1 });
});

test("a missing network key is logged every time but costs at most 100 writes a day", async (t) => {
  const e = { ...realEnv(), NETWORK_KEY: undefined };
  const said = t.mock.method(console, "error", () => {});
  e.db.exec("INSERT INTO refusals (day, why, n) VALUES (date('now'), 'no_key', 99)");
  const before = changed(e);
  for (let i = 0; i < 3; i++) {
    const reply = await worker.fetch(from(anotherNetwork()), e);
    assert.equal(reply.status, 503);
    assert.equal(reply.headers.get("X-Crosstune-Refused"), "no_key");
  }
  assert.equal(said.mock.calls.length, 3);
  assert.deepEqual(refusals(e), { no_key: 100 });
  assert.equal(changed(e) - before, 1);
  assert.equal(rows(e), 0);
  e.db.close();
});

test("refusals at a report limit are counted up to 1000 a day for each reason, then cost no write", async () => {
  const e = realEnv();
  fill(e, 500);
  e.db.exec("INSERT INTO refusals (day, why, n) VALUES (date('now'), 'day_full:user', 998)");
  // Each one is turned away: the first two are counted, and the rest change nothing.
  for (let i = 0; i < 5; i++) assert.equal((await worker.fetch(from(anotherNetwork()), e)).status, 429);
  assert.deepEqual(refusals(e), { "day_full:user": 1000 });
});

/** Rows SQLite changed since the database was made, by the Worker's statements and the triggers they set off. */
const changed = (e) => Number(e.db.prepare("SELECT total_changes() AS n").get().n);

test("once the day or the table is full, a report writes only its refusal, and no network's count, sent apart or at once", async () => {
  for (const slow of [false, true]) {
    const e = realEnv({ slow });
    fill(e, 500);
    const before = changed(e);
    const send = () => worker.fetch(from(anotherNetwork()), e);
    const answers = slow ? await Promise.all(Array.from({ length: 50 }, send)) : await Array.from({ length: 50 }).reduce(async (all) => [...(await all), await send()], []);
    assert.ok(answers.every((it) => it.status === 429));
    assert.equal(networkDays(e), 0);
    assert.deepEqual(refusals(e), { "day_full:user": 50 });
    assert.equal(changed(e) - before, 50);
    const full = realEnv({ slow });
    hold(full, "user", 50 * MB);
    const fullBefore = changed(full);
    const turned = await Promise.all(Array.from({ length: 50 }, () => worker.fetch(from(anotherNetwork()), full)));
    assert.ok(turned.every((it) => it.status === 429));
    assert.equal(networkDays(full), 0);
    assert.deepEqual(refusals(full), { "kept_full:user": 50 });
    assert.equal(changed(full) - fullBefore, 50);
  }
});

test("a flood from many networks writes the networks of the reports kept, and at most 1000 refusals a reason", async () => {
  const e = realEnv();
  const before = changed(e);
  for (let i = 0; i < 2000; i++) await worker.fetch(from(anotherNetwork()), e);
  assert.equal(rows(e), 500);
  assert.equal(networkDays(e), 500);
  assert.deepEqual(refusals(e), { "day_full:user": 1000 });
  // Each report kept: its network, itself and two counts. Each refusal past 1000 changes nothing.
  assert.equal(changed(e) - before, 500 * 4 + 1000);
});

test("a full day of 200-byte reports with ids, refusals and cleanup fits the D1 write budget", async (t) => {
  const e = realEnv({ clock: true });
  t.mock.timers.enable({ apis: ["Date"], now: Date.parse("2030-07-01T04:17:00Z") });
  const places = shares.reduce((sum, share) => sum + share.places, 0);
  const before = changed(e);
  let sent = 0;
  for (const { kind, problem, places } of shares) {
    for (let i = 0; i < places; i++) {
      const id = ID.slice(0, -4) + String(++sent).padStart(4, "0");
      assert.equal((await worker.fetch(from(anotherNetwork(), sized(problem, 200, id)), e)).status, 204);
    }
    assert.equal(bytes(e, kind), places * 200);
    assert.equal(extraBytes(e, kind), 0);
    e.statements.length = 0;
  }
  const kept = changed(e) - before;
  assert.equal(kept, 4 * places); // one report, two counts and its network
  assert.equal(networkDays(e), places);
  // Age the whole day, with the date counts gone as on a daily clear-out. Include three stale date counts
  // and ten expired refusal totals. A single clear-out can span two busy dates when reports straddle 04:17.
  e.db.exec(`UPDATE reports SET at = datetime('${today()} 04:17:00', '-181 days');
    DELETE FROM report_counts WHERE key < date('${today()}', '-1 day');
    UPDATE report_counts SET key = date('${today()}', '-2 days') || substr(key, 11) WHERE key NOT LIKE 'bytes:%';
    UPDATE network_days SET day = date('${today()}', '-1 day');`);
  const reasons = ["no_key", ...shares.flatMap(({ kind }) => ["network", "day_full", "kept_full"].map((why) => `${why}:${kind}`))];
  const expired = e.db.prepare("INSERT INTO refusals VALUES (date(?, '-181 days'), ?, 1000)");
  for (const why of reasons) expired.run(today(), why);
  e.db.exec("SAVEPOINT clear");
  const after = changed(e);
  await worker.scheduled({}, e);
  const cleared = changed(e) - after;
  assert.equal(cleared, 3 * places + 3 + reasons.length); // the report, table bytes, network, then the old counts
  assert.equal(rows(e), 0);
  // SQLite total_changes() omits indexes. Budget a write to both indexes on each insert and delete, and
  // each report limit up to 1000. A key outage can happen even on a day all the reports get through.
  const indexes = e.db.prepare("SELECT count(*) AS n FROM pragma_index_list('reports')").get().n;
  const reportLimits = (reasons.length - 1) * 1000;
  const outage = 100;
  const writes = kept + cleared + 2 * places * indexes + reportLimits + outage;
  assert.equal(writes, 75113);
  // Yesterday's clear-out kept reports exactly 180 days old. Today's can also take every report from
  // the following date if they came in before 04:17. The network counts still expire one date at a time.
  e.db.exec(`ROLLBACK TO clear;
    INSERT INTO reports (at, version, problem, comment, report_id)
      SELECT datetime(at, '+1 day', '-1 second'), version, problem, comment, '1' || substr(report_id, 2) FROM reports;
    DELETE FROM report_counts WHERE key < date('${today()}', '-2 days');`);
  assert.equal(rows(e), 2 * places);
  const again = changed(e);
  await worker.scheduled({}, e);
  const clearedBoth = changed(e) - again;
  assert.equal(clearedBoth, cleared + 2 * places);
  assert.equal(rows(e), 0);
  const withKey = kept + clearedBoth + 3 * places * indexes + reportLimits;
  assert.equal(withKey, 99013);
  assert.equal(withKey + outage, 99113);
  assert.ok(withKey + outage < 100000);
  e.db.close();
});

test("the daily clear-out forgets past days' networks, old day counts and old refusals", async () => {
  const e = realEnv();
  await worker.fetch(from("203.0.113.7"), e);
  fill(e, 1, "-1 days");
  e.db.exec("INSERT INTO network_days (key, day, n) VALUES ('old', date('now', '-1 days'), 3)");
  e.db.exec("INSERT INTO report_counts (key, n) VALUES (date('now', '-2 days') || ':user', 4)");
  e.db.exec("INSERT INTO refusals (day, why, n) VALUES (date('now', '-181 days'), 'network:user', 1), (date('now', '-179 days'), 'network:user', 2)");
  await worker.scheduled({}, e);
  assert.deepEqual(e.db.prepare("SELECT day FROM network_days").all().map((it) => it.day), [today()]);
  // Today's and yesterday's counts stay, and what the table holds.
  assert.deepEqual(e.db.prepare("SELECT key FROM report_counts ORDER BY key").all().map((it) => it.key), [`${yesterday()}:user`, `${today()}:user`, "bytes:user"]);
  assert.deepEqual(counts(e), recounted(e));
  // Rows by day, so one reason's two days can't pass for one.
  const days = e.db.prepare("SELECT day, n FROM refusals ORDER BY day").all().map((it) => `${it.day}=${it.n}`);
  assert.deepEqual(days, [`${new Date(Date.now() - 179 * 86400000).toISOString().slice(0, 10)}=2`]);
});

test("a delete of the daily clear-out that fails doesn't stop the others, and the run fails after, with its error", async (t) => {
  const e = realEnv();
  fill(e, 1, "-200 days");
  e.db.exec("INSERT INTO network_days (key, day, n) VALUES ('old', date('now', '-1 days'), 3)");
  e.db.exec("INSERT INTO refusals (day, why, n) VALUES (date('now', '-181 days'), 'network:user', 1)");
  const said = t.mock.method(console, "error", () => {});
  const broken = new Error("D1 is down");
  // The first delete, of old reports, fails; so does the third.
  const failing = { ...e, DB: { prepare: (sql) => (/^DELETE FROM (reports|report_counts) /.test(sql) ? { bind: () => ({ run: async () => { throw broken; } }) } : e.DB.prepare(sql)) } };
  await assert.rejects(worker.scheduled({}, failing), (error) => error instanceof AggregateError && error.errors.length === 2 && error.errors.every((it) => it === broken));
  assert.equal(networkDays(e), 0);
  assert.deepEqual(refusals(e), {});
  assert.equal(rows(e), 1);
  assert.equal(said.mock.callCount(), 2);
  assert.match(said.mock.calls[0].arguments[0], /DELETE FROM reports/);
});

test("a kept report is kept whole in the real table, with what it says", async () => {
  const e = realEnv();
  assert.equal((await worker.fetch(post(reading), e)).status, 204);
  const kept = e.db.prepare("SELECT version, title, problem, lyric_line, word, right_reading FROM reports").all();
  assert.deepEqual(kept.map((it) => ({ ...it })), [{ version: "2.25.0", title: "Demo", problem: "wrong_reading", lyric_line: "空の花 again", word: "花", right_reading: "はな" }]);
});

test("every statement a report costs looks rows up, never reads the table through, kept or turned away", async () => {
  const e = realEnv({ slow: true });
  fill(e, 499);
  // Two at once for the day's last place: one kept, the other turned away by the batch.
  await Promise.all([worker.fetch(from(anotherNetwork()), e), worker.fetch(from(anotherNetwork()), e)]);
  // Kept, then turned away for the network.
  for (let i = 0; i < 71; i++) await worker.fetch(from("2001:db8::1", found), e);
  await worker.fetch(from("2001:db8::1", keptTiming), e);
  hold(e, "kept", 150 * MB);
  await worker.fetch(from("2001:db8::1", keptTiming), e);
  // For each kind: reading the limits, keeping the report. Once: counting the network, and a refusal.
  const asked = new Set(e.statements.map((it) => it.sql));
  assert.equal(asked.size, 8);
  for (const { sql, values } of e.statements) {
    const plan = e.db.prepare(`EXPLAIN QUERY PLAN ${sql}`).all(...values).map((it) => it.detail);
    // SCAN reads every row; SEARCH goes straight to the rows it wants.
    assert.deepEqual(plan.filter((it) => /\bSCAN\b/.test(it) && !/CONSTANT ROW/.test(it)), [], `${sql}\n${plan.join("\n")}`);
  }
});

test("control characters and the marks that turn text around are never kept", async () => {
  const e = env();
  const odd = "a\u001b[31mred\u0007\u0000\u007f\u0085\u009b2J‮evil⁦x⁩‪‫‬‭";
  const body = {
    ...timing,
    comment: `${odd}\r\nnext\ttab after end`,
    song: { ...timing.song, title: `Demo${odd}\nline`, artist: "\u001b\u0007 ", log: "1000 said\r\n2000 lines\u001b[2K", timing: [{ line: `one\u001b]0;x\u0007\ntwo`, timedMs: 1, heardMs: 2 }] },
  };
  assert.equal((await worker.fetch(post(body), e)).status, 400);
  assert.equal((await worker.fetch(post({ ...body, song: { ...body.song, artist: "Band‮" } }), e)).status, 204);
  const values = e.saved[0].values;
  // Only a comment and the log keep their lines; elsewhere a break or a tab is a space.
  assert.equal(values[11], "a[31mred2Jevilx\nnext tab\nafter\nend");
  assert.equal(values[2], "Demoa[31mred2Jevilx line");
  assert.equal(values[3], "Band");
  assert.equal(values[17], "1000 said\n2000 lines[2K");
  assert.deepEqual(JSON.parse(values[10]), [{ line: "one]0;x two", timedMs: 1, heardMs: 2 }]);
  const word = readReport(JSON.stringify({ ...reading, reading: { ...reading.reading, word: "花\u001b", shown: "‮か", right: "\u0007", line: "a\nb" } }));
  assert.deepEqual([word.word, word.shown, word.right, word.line], ["花", "か", null, "a b"]);
  // Cut to its longest after they're gone, so they take no room.
  assert.equal(readReport(JSON.stringify({ version: "2.25.0", comment: "\u001b".repeat(5000) + "x".repeat(2000) })).comment.length, 2000);
});

test("every 'not now' is a 429 or 503, and every report never taken a 400, 413 or 415: the app keeps or drops by that", async (t) => {
  t.mock.method(console, "error", () => {});
  const later = [];
  const never = [];
  // The minute's limit, a network's day, a full day, a full table, and no secret.
  later.push((await worker.fetch(from("203.0.113.7"), { ...realEnv(), LIMIT: { limit: async () => ({ success: false }) } })).status);
  const e = realEnv();
  for (let i = 0; i < 11; i++) await worker.fetch(from("203.0.113.7"), e);
  later.push((await worker.fetch(from("203.0.113.8"), e)).status);
  const day = realEnv();
  fill(day, 500);
  later.push((await worker.fetch(from(anotherNetwork()), day)).status);
  const table = realEnv();
  hold(table, "user", 50 * MB);
  later.push((await worker.fetch(from(anotherNetwork()), table)).status);
  later.push((await worker.fetch(from(anotherNetwork()), { ...realEnv(), NETWORK_KEY: undefined })).status);
  // Not JSON, not a report, too big, not sent as JSON.
  never.push((await worker.fetch(from(anotherNetwork(), "not json"), realEnv())).status);
  never.push((await worker.fetch(from(anotherNetwork(), { song: {} }), realEnv())).status);
  never.push((await worker.fetch(from(anotherNetwork(), { ...song, comment: "x".repeat(60 * 1024) }), realEnv())).status);
  never.push((await worker.fetch(from(anotherNetwork(), song, { "Content-Type": "text/plain" }), realEnv())).status);
  assert.deepEqual(later, [429, 429, 429, 429, 503]);
  assert.deepEqual(never, [400, 400, 413, 415]);
});

const ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
const withId = (body, id = ID) => ({ ...body, id });

test("a report sent again with its id is kept once, answered as kept, and counted once", async () => {
  const e = realEnv();
  for (let i = 0; i < 3; i++) assert.equal((await worker.fetch(from("203.0.113.1", withId(found)), e)).status, 204, `send ${i}`);
  assert.equal(rows(e), 1);
  assert.equal(e.db.prepare("SELECT report_id FROM reports").get().report_id, ID);
  assert.equal(counted(e, `${today()}:found`), 1);
  assert.equal(Number(e.db.prepare("SELECT n FROM network_days").get().n), 1);
  assert.deepEqual(refusals(e), {});
  // Another id, or none, is another report.
  assert.equal((await worker.fetch(from("203.0.113.1", withId(found, "1b4e28ba-2fa1-41d2-883f-0016d3cca427")), e)).status, 204);
  assert.equal((await worker.fetch(from("203.0.113.1", found), e)).status, 204);
  assert.equal((await worker.fetch(from("203.0.113.1", found), e)).status, 204);
  assert.equal(rows(e), 4);
  assert.deepEqual(counts(e), recounted(e));
});

test("a report the table has is answered as kept even when its kind, its day or its network is full", async () => {
  const e = realEnv();
  assert.equal((await worker.fetch(from("203.0.113.1", withId(song)), e)).status, 204);
  for (let i = 0; i < 9; i++) assert.equal((await worker.fetch(from("203.0.113.1"), e)).status, 204);
  assert.equal((await worker.fetch(from("203.0.113.1"), e)).status, 429);
  hold(e, "user", 50 * MB);
  fill(e, 500);
  assert.equal((await worker.fetch(from("203.0.113.1", withId(song)), e)).status, 204);
  assert.equal(Number(e.db.prepare("SELECT count(*) AS n FROM reports WHERE report_id = ?").get(ID).n), 1);
  assert.deepEqual(refusals(e), { "network:user": 1 });
});

test("the same report sent twice at once is kept once", async () => {
  const e = realEnv({ slow: true });
  const answers = await Promise.all([0, 1, 2].map(() => worker.fetch(from(anotherNetwork(), withId(found)), e)));
  assert.deepEqual(answers.map((it) => it.status), [204, 204, 204]);
  assert.equal(rows(e), 1);
  assert.equal(networkDays(e), 1);
  assert.deepEqual(counts(e), recounted(e));
});

test("only an id as the app makes it is kept, and anything else is a report without one", () => {
  assert.equal(readReport(JSON.stringify(withId(found))).id, ID);
  for (const id of [ID.toUpperCase(), `${ID}0`, ` ${ID}`, "not an id", 7, null, {}, [ID]]) {
    assert.equal(readReport(JSON.stringify(withId(found, id))).id, null, String(id));
  }
  assert.equal(readReport(JSON.stringify(found)).id, null);
});

test("the ids take no more room than they're counted for, so the shares still fit in D1's 500 MB", () => {
  const e = realEnv();
  fill(e, 20000, "+0 seconds", "no_lyrics", 400);
  e.db.exec("UPDATE reports SET report_id = lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)), 2) || '-a' || substr(hex(randomblob(2)), 2) || '-' || hex(randomblob(6)))");
  e.db.exec("VACUUM");
  const pages = Number(e.db.prepare("PRAGMA page_count").get().page_count) * Number(e.db.prepare("PRAGMA page_size").get().page_size);
  const ratio = pages / bytes(e, "found");
  assert.ok(ratio > 0.9 && ratio < 1.1, `${ratio}`);
  assert.deepEqual(counts(e), recounted(e));
});

/** A database as it was before report ids: the table without the column, and the triggers that don't count it. */
function beforeIds() {
  const schema = readFileSync(new URL("./schema.sql", import.meta.url), "utf8")
    .replace(/,\n(\s*--[^\n]*\n)*\s*report_id TEXT\n\);/, "\n);").replace(/\n(--[^\n]*\n)*CREATE UNIQUE INDEX[^\n]*\n/, "\n");
  const limits = readFileSync(new URL("./limits.sql", import.meta.url), "utf8")
    .replace(/\n(--[^\n]*\n)*SELECT report_id FROM reports LIMIT 0;\n/, "\n")
    .replace(/ \+ 2 \* coalesce\(length\(CAST\((NEW\.|OLD\.)?report_id AS BLOB\)\), 0\)/g, "");
  assert.ok(!schema.includes("report_id") && !limits.includes("report_id"));
  const e = realEnv();
  e.db.exec("DROP TABLE reports; DROP TABLE report_counts;");
  e.db.exec(schema);
  e.db.exec(limits);
  return e;
}

/** The triggers on the reports, each as SQLite keeps it. */
const triggers = (e) => e.db.prepare("SELECT name, sql FROM sqlite_master WHERE type = 'trigger' ORDER BY name").all().map((row) => ({ ...row }));

test("daily bytes upgrade counts existing reports, preserves retries and leaves the old limits working until migration", async (t) => {
  const e = realEnv();
  const migration = readFileSync(new URL("./migrations/0002_daily_bytes.sql", import.meta.url), "utf8");
  const limits = readFileSync(new URL("./limits.sql", import.meta.url), "utf8");
  const send = (body) => worker.fetch(from("203.0.113.7", body), e);
  const report = sized(null, 250, ID);
  assert.equal((await send(report)).status, 204);
  spend(e, shares[0], 125001);
  fill(e, 1, "-1 day", "kept_timing", 1000);
  fill(e, 1, "-3 days", "no_lyrics", 2000);
  const before = counts(e);
  const networks = e.db.prepare("SELECT * FROM network_days").all();
  // The old counts table has only key and n. A trigger stands in for the old Worker's triggers.
  e.db.exec(`DROP TRIGGER report_counted; DROP TRIGGER report_uncounted; DROP TRIGGER report_recounted;
    ALTER TABLE report_counts DROP COLUMN extra_bytes;
    CREATE TRIGGER report_counted AFTER INSERT ON reports BEGIN
      UPDATE report_counts SET n = n + 1 WHERE key = date(NEW.at) || ':user';
    END;`);
  const old = triggers(e);
  assert.throws(() => e.db.exec(limits), /no such column: extra_bytes/);
  assert.deepEqual(triggers(e), old);
  e.db.exec("BEGIN");
  e.db.exec(migration);
  assert.equal(extraBytes(e, "user"), 0);
  e.db.exec(limits);
  assert.deepEqual(counts(e), before);
  e.db.exec("ROLLBACK");
  assert.deepEqual(triggers(e), old);
  e.db.exec(migration);
  e.db.exec(limits);
  e.db.exec(limits);
  assert.throws(() => e.db.exec(migration), /duplicate column name: extra_bytes/);
  assert.deepEqual(counts(e), before);
  assert.deepEqual(e.db.prepare("SELECT * FROM network_days").all(), networks);
  assert.equal(rows(e), 8);
  assert.equal((await send(report)).status, 204);
  assert.equal((await send(sized(null, 200))).status, 429);
  assert.deepEqual(refusals(e), { "day_full:user": 1 });
  t.mock.timers.enable({ apis: ["Date"], now: Date.now() + 86400000 });
  assert.equal((await send(sized(null, 200))).status, 204);
  assert.equal(rows(e), 9);
});

test("limits.sql run before migrations/0001_report_id.sql stops before it drops anything, and the triggers there keep counting", () => {
  const e = beforeIds();
  fill(e, 2, "+0 seconds", "no_lyrics", 100);
  const old = triggers(e);
  assert.deepEqual(old.map((it) => it.name), ["report_counted", "report_recounted", "report_uncounted"]);
  assert.throws(() => e.db.exec(readFileSync(new URL("./limits.sql", import.meta.url), "utf8")), /no such column: report_id/);
  assert.deepEqual(triggers(e), old);
  fill(e, 1, "+0 seconds", "no_lyrics", 100);
  e.db.exec("DELETE FROM reports WHERE rowid = (SELECT min(rowid) FROM reports)");
  assert.equal(rows(e), 2);
  assert.deepEqual(counts(e), recounted(e));
});

test("migrations/0001_report_id.sql, then limits.sql, takes a table from before ids to one that keeps each once", async () => {
  const e = beforeIds();
  fill(e, 3, "+0 seconds", "no_lyrics", 100);
  const migration = readFileSync(new URL("./migrations/0001_report_id.sql", import.meta.url), "utf8");
  const limits = readFileSync(new URL("./limits.sql", import.meta.url), "utf8");
  e.db.exec(migration);
  e.db.exec(limits);
  assert.equal(rows(e), 3);
  for (let i = 0; i < 2; i++) assert.equal((await worker.fetch(from("203.0.113.1", withId(found)), e)).status, 204);
  assert.equal(rows(e), 4);
  assert.deepEqual(counts(e), recounted(e));
  // Run again, limits.sql changes nothing, and the migration says it ran already, as its comment says.
  e.db.exec(limits);
  assert.deepEqual(counts(e), recounted(e));
  assert.throws(() => e.db.exec(migration), /duplicate column name: report_id/);
  assert.match(migration, /duplicate column name: report_id/);
  assert.deepEqual(counts(e), recounted(e));
});
