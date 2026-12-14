// Takes the problems people report from Crosstune and keeps them private, in D1, to be read by
// hand. Nothing here posts anywhere public: a comment, or a song, may say something personal by
// mistake. The IP address only counts reports against the limits: it isn't kept. Each network is
// counted for the day under a key made with a secret, which can't be traced back to it without the
// secret (limits.sql).

import { networkOf, senderKey } from "./sender.js";

/** More than a report with a long comment, every line put in time by hand and a minute of timing log needs. */
const MAX_BYTES = 48 * 1024;

/** The longest each text may be, in characters. */
const LIMITS = {
  version: 40, android: 40, title: 300, artist: 300, app: 100, source: 100, comment: 2000, line: 300, appPackage: 150, log: 8192, recording: 200,
  word: 100, shown: 300, reader: 100, language: 20, right: 100,
};

/**
 * The problems the app finds with a song by itself, and reports when the user lets it. "kept_timing" is a song's
 * timing an earlier version kept, sent once: by hand or by ear, the app can't tell.
 */
const PROBLEMS = new Set(["no_lyrics", "no_timing", "timed_by_hand", "sung_off", "no_chords", "kept_timing"]);

/** A reading the user marked wrong, on the word itself: sent only when they tap Send. */
const WRONG_READING = "wrong_reading";

/** What read a word, as the app names it, joined by "+" when more than one did: "ipadic+unidic". */
const READER = /^[a-z_]+(\+[a-z_]+)*$/;

/** The script a word was read in, as the app names it: "japanese". */
const LANGUAGE = /^[a-z_]+$/;

/**
 * A report's own id, as the app makes it: a random UUID, nothing about the phone. A report
 * sent again, as the box got it but the app never heard so, has the same one, and is kept once. A report without
 * one, as old apps send, is kept each time it comes.
 */
const REPORT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** What Android allows a package to be named: dotted words of letters, digits and underscores. */
const PACKAGE = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$/;

/** The most lines put in time by hand a report keeps: the first ones, when the app sent more. */
const MAX_POINTS = 300;

/** How long a report is kept, as the privacy policy promises. Not exported: Workers take every export for an entrypoint. */
const KEEP_DAYS = 180;

/**
 * What a report is, for the limits: one a person sends ("user", a problem in the lyrics or a reading marked wrong),
 * one the app finds live ("found"), or a song's timing an earlier version kept ("kept"). Each kind has its own room,
 * so one can't use up another's.
 */
export function kindOf(problem) {
  if (problem === KEPT_TIMING) return "kept";
  return PROBLEMS.has(problem) ? "found" : "user";
}

/** The timing an earlier version kept, as v2.24.0 on sends it (AutoReports.EARLIER). */
const KEPT_TIMING = "kept_timing";

/**
 * The most reports one network (an IPv4 /24, an IPv6 /48) may send in a day (UTC), for each kind: room for 3 phones on
 * their busiest day, as homes and carriers share addresses. In 115 real reports over 14 days, one phone sent at most
 * 3 reports of its own a day, and found at most 22 problems. One phone's first start of a new version owes up to 200
 * timings it kept, sent until one is turned away; the rest wait on the phone for a later start.
 */
const NETWORK_A_DAY = { user: 10, found: 70, kept: 200 };

/**
 * The most reports of each kind kept from one day (UTC), whoever sent them: the last wall when many networks send at
 * once. Each kind has its own share, and a sender can claim any kind, so a flood fills one share and the others hold.
 * The first two are over 100 times their real peaks of 3 and 22. The third fits 15 phones' backlogs of small
 * timings. Bigger ones may take several days. The daily byte count goes on the row already written for that day,
 * so keeping a report still writes two counts (limits.sql).
 */
const SHARE_A_DAY = { user: 500, found: 2500, kept: 3000 };

/**
 * The last places of a kind's day kept for a network's first report of it that day: past the rest, a network that
 * sent one already waits for the next day. A person's own report turned away is lost unless they send it again, so
 * half of theirs is kept so. A flood then needs 25 networks for the first half and 250 more for the rest, not 50 in
 * all (Issue #958). Honest use meets it only on a day with 250 of them, over 80 times the real peak of 3. A problem
 * found and a timing kept from before wait on the phone when turned away, so theirs keep none.
 */
const FOR_FIRSTS = { user: SHARE_A_DAY.user / 2 };

/**
 * Each kind's share of the table, in the bytes limits.sql counts. Spend at most a 200th each UTC day. Just before
 * the daily clear-out, 180 days of reports can span parts of 182 dates. That leaves 18 days' room for older data
 * or late clear-outs. The table limit still holds if there's more than that when the Worker changes.
 */
const SHARE_BYTES = { user: 50_000_000, found: 150_000_000, kept: 150_000_000 };
const BUDGET_DAYS = 200;

/**
 * Every place has room for an ordinary report, even after a flood of large ones. Only the bytes above that count
 * against the rest of the day's room (125000, 125000 and 150000 bytes). Tiny reports can't add to it. Keep half
 * of that room for each network's first of the kind, enough for another 48 KiB report even when storing its timing
 * makes it bigger. These sizes must match limits.sql. Nothing new is counted against a network.
 */
const ORDINARY_BYTES = { user: 250, found: 250, kept: 200 };

/** The kinds, in the order the limits are named. */
const KINDS = ["user", "found", "kept"];

/** How many refusals for each reason a day are counted: past it, a refusal costs no write. */
const MAX_REFUSALS = 1000;
// A missing key also logs an error on every request. Leave room for a cleanup spanning two dates
// even if the key goes missing for part of a busy day.
const MAX_KEY_REFUSALS = 100;

/** What every version of the app sends a report as, OkHttp's "application/json; charset=utf-8", with or without the charset. */
const JSON_TYPE = /^application\/json\s*(;\s*charset=utf-8\s*)?$/i;

/** The columns a report fills, in the order its values are bound. */
const COLUMNS =
  "version, android, title, artist, app, timed, synced, sung, length_ms, source, timing, comment, problem, app_package, speed, lead_ms, early_ms, timing_log, recording, " +
  "lyric_line, word, reading_shown, reader, language, right_reading, report_id";

/** How many values a report binds: when it came in, then each column. */
const VALUES = 1 + COLUMNS.split(",").length;

/**
 * Count the values about to go in, as limits.sql does. The timing JSON can grow when we put it in order. SQLite
 * writes an integral REAL speed with ".0" when cast to bytes. The id, always ASCII, also goes in its index.
 */
function storedBytes(values, report) {
  const utf8 = new TextEncoder();
  const size = values.reduce((sum, value) => value === null ? sum : sum + utf8.encode(value).length, 64);
  return size + (Number.isInteger(report.speed) ? 2 : 0) + (report.id?.length ?? 0);
}

/**
 * The bytes of [kind] the table holds, how many came in on the day bound at [day], and how many the network bound at
 * [key] sent that day, as limits.sql keeps them. Each reads one row, never the reports.
 */
const heldOf = (kind) => `coalesce((SELECT n FROM report_counts WHERE key = 'bytes:${kind}'), 0)`;
const dayOf = (kind, day) => `coalesce((SELECT n FROM report_counts WHERE key = ?${day} || ':${kind}'), 0)`;
const extraOf = (kind, day) => `coalesce((SELECT extra_bytes FROM report_counts WHERE key = ?${day} || ':${kind}'), 0)`;
const sentOf = (key) => `coalesce((SELECT n FROM network_days WHERE key = ?${key}), 0)`;
/** Whether the table has the report with the id bound at [id]: never for one without, as NULL equals nothing. */
const storedOf = (id) => `EXISTS (SELECT 1 FROM reports WHERE report_id = ?${id})`;

/**
 * The same decision before writing, in the insert itself and after a race. Both statements bind the limits
 * right after the report id. A stored id comes first, even on a full day. A report that fits its ordinary
 * place can still go in when all the extra bytes have gone.
 */
function reason(kind, id) {
  const day = id + 1;
  const key = id + 2;
  const most = id + 3;
  const size = id + 4;
  const ordinary = ORDINARY_BYTES[kind];
  const extra = SHARE_BYTES[kind] / BUDGET_DAYS - SHARE_A_DAY[kind] * ordinary;
  return `CASE WHEN ${storedOf(id)} THEN 'stored' ` +
    `WHEN ${heldOf(kind)} + ?${size} > ${SHARE_BYTES[kind]} THEN 'kept_full' ` +
    `WHEN ${dayOf(kind, day)} >= ${SHARE_A_DAY[kind]} THEN 'day_full' ` +
    `WHEN ${sentOf(key)} >= ?${most} THEN 'network' ` +
    (kind in FOR_FIRSTS ? `WHEN ${dayOf(kind, day)} >= ${SHARE_A_DAY[kind] - FOR_FIRSTS[kind]} AND ${sentOf(key)} > 0 THEN 'day_full' ` : "") +
    `WHEN ${extraOf(kind, day)} + max(0, ?${size} - ${ordinary}) > ` +
    `CASE WHEN ?${size} > ${ordinary} AND ${sentOf(key)} > 0 THEN ${extra / 2} ELSE ${extra} END THEN 'day_full' END`;
}

const CHECK = Object.fromEntries(KINDS.map((kind) => [kind,
  `SELECT ${reason(kind, 1)} AS why`,
]));

/** The id is the last value of the report itself. Only the limits use the four values after it. */
const INSERT = Object.fromEntries(KINDS.map((kind) => [kind,
  `INSERT INTO reports (at, ${COLUMNS}) SELECT ${Array.from({ length: VALUES }, (_, i) => `?${i + 1}`).join(", ")} ` +
  `WHERE ${reason(kind, VALUES)} IS NULL`,
]));

/**
 * One more report from a network on its day, only when the statement before it kept one: SQLite's changes() counts
 * the rows that statement put in itself, not its triggers'. It runs in the same batch, one transaction, so a count
 * never stays without its report, and a report never goes in without its count.
 */
const COUNT_NETWORK = "INSERT INTO network_days (key, day, n) SELECT ?1, ?2, 1 WHERE changes() = 1 ON CONFLICT (key) DO UPDATE SET n = n + 1";

/** One more report turned away on its day, up to the limit for that reason. */
const REFUSE = `INSERT INTO refusals (day, why, n) VALUES (?, ?, 1) ON CONFLICT (day, why) DO UPDATE SET n = n + 1 WHERE n < ?`;

/** What the daily clear-out deletes: reports past the days they're kept, then the counts no one asks anymore. */
const CLEAR_OUT = [
  ["DELETE FROM reports WHERE at < datetime('now', ?)", `-${KEEP_DAYS} days`],
  ["DELETE FROM network_days WHERE day < date('now')"],
  ["DELETE FROM report_counts WHERE key NOT LIKE 'bytes:%' AND key < date('now', '-1 day')"],
  ["DELETE FROM refusals WHERE day < date('now', ?)", `-${KEEP_DAYS} days`],
];

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname !== "/reports") return status(404);
    if (request.method !== "POST") return status(405);
    // Only as JSON, as the app sends it. A web page can make its visitors' browsers send plain text or a form
    // anywhere, without asking first; JSON needs the receiver's leave, which this never gives.
    if (!JSON_TYPE.test(request.headers.get("Content-Type") ?? "")) return status(415);
    if (Number(request.headers.get("Content-Length") ?? 0) > MAX_BYTES) return status(413);
    // A report the old address passes on (forward.js) was counted there for the minute, against its sender's own
    // address, which it passes on too. From here they all come from Cloudflare's, and would count as one sender.
    const passedOn = await sameKey(request.headers.get("X-Crosstune-Passed-On"), env.FORWARD_KEY);
    const address = (passedOn ? request.headers.get("X-Crosstune-Sender") : null) ?? request.headers.get("CF-Connecting-IP");
    if (!passedOn) {
      const { success } = await env.LIMIT.limit({ key: senderKey(address) });
      if (!success) return refused(429, "minute");
    }
    const text = await request.text();
    if (new TextEncoder().encode(text).length > MAX_BYTES) return status(413);
    const report = readReport(text);
    if (!report) return status(400);
    // Without the secret, a network can't be counted without keeping its address, so nothing is kept: the limits
    // are what keep one sender from turning everyone else's reports away. Deploying asks for it (secrets.required in
    // wrangler.jsonc), so only a mistake gets here.
    // The one clock a report is counted by: when it came in, its day's share, its network's day and its refusal all
    // take their day from here, so none of them can fall on another day at midnight.
    const { at, day } = momentOf(new Date());
    if (!env.NETWORK_KEY) {
      console.error("NETWORK_KEY isn't set: no report is kept until it is (wrangler secret put NETWORK_KEY)");
      await refuse(env, day, "no_key", MAX_KEY_REFUSALS);
      return refused(503, "no_key");
    }
    const kind = kindOf(report.problem);
    const key = await networkDayKey(env.NETWORK_KEY, day, kind, networkOf(address));
    const most = NETWORK_A_DAY[kind];
    const values = [
      at, report.version, report.android, report.title, report.artist, report.app,
      report.timed, report.synced, report.sung, report.lengthMs, report.source, report.timing, report.comment, report.problem,
      report.appPackage, report.speed, report.leadMs, report.earlyMs, report.timingLog, report.recording,
      report.line, report.word, report.shown, report.reader, report.language, report.right, report.id,
    ];
    const limits = [day, key, most, storedBytes(values, report)];
    const check = () => env.DB.prepare(CHECK[kind]).bind(report.id, ...limits);
    const why = (await check().first())?.why;
    if (why) return turnAway(env, day, kind, why);
    // Reports in flight at once can all read room above. The batch is one transaction: the report goes in only if
    // there is still room, its network is counted only if it went in, and the last statement reads why it didn't.
    const [kept, , after] = await env.DB.batch([
      env.DB.prepare(INSERT[kind]).bind(...values, ...limits),
      env.DB.prepare(COUNT_NETWORK).bind(key, day),
      check(),
    ]);
    if (kept.meta.changes !== 0) return status(204);
    return turnAway(env, day, kind, after.results[0].why);
  },

  // Once a day, the reports older than the policy allows go, and the counts no one asks anymore. Each delete runs
  // whatever happened to the others, so one that fails can't keep old reports past the days the policy promises;
  // the run still fails after, with each error, so it's seen.
  async scheduled(controller, env) {
    const errors = [];
    for (const [sql, ...values] of CLEAR_OUT) {
      try {
        await env.DB.prepare(sql).bind(...values).run();
      } catch (error) {
        console.error(`The daily clear-out couldn't run ${sql}:`, error);
        errors.push(error);
      }
    }
    if (errors.length > 0) throw new AggregateError(errors, "The daily clear-out failed in part");
  },
};

function status(code) {
  return new Response(null, { status: code });
}

/**
 * A report of [kind] turned away on [day] for [why] ("network", "day_full" or "kept_full"): counted, and answered with
 * 429. One the table has already ("stored") is answered as kept, as it was, and counted nowhere.
 */
async function turnAway(env, day, kind, why) {
  if (why === "stored") return status(204);
  await refuse(env, day, `${why}:${kind}`);
  return refused(429, why.endsWith("_full") ? "full" : why);
}

/**
 * A report turned away, saying [why]: "minute", "network", "full" or "no_key". The app reads only the status, so keep
 * 429 (and 503) for "not now" and 400, 413 and 415 for a report that is never taken. For "not now", a timing it owes
 * and a problem it found wait on the phone for a later start, and a person's own report says it wasn't sent. A report
 * that is never taken is deleted on the phone. The reason is for whoever looks at the answer.
 */
function refused(code, why) {
  return new Response(null, { status: code, headers: { "X-Crosstune-Refused": why } });
}

/** Counts a report turned away on [day] for [why], up to [limit]. */
async function refuse(env, day, why, limit = MAX_REFUSALS) {
  await env.DB.prepare(REFUSE).bind(day, why, limit).run();
}

/**
 * [now] as a report is counted by: [at], when it came in, written as SQLite's CURRENT_TIMESTAMP writes it (UTC, to the
 * second), so the clear-out and the triggers read it as before; and [day], its UTC day, the one limits.sql's
 * triggers take from [at].
 */
function momentOf(now) {
  const iso = now.toISOString();
  return { at: `${iso.slice(0, 10)} ${iso.slice(11, 19)}`, day: iso.slice(0, 10) };
}

/**
 * Whether [given] is [key], compared in constant time: both are hashed with SHA-256 first, so the compare is always
 * of 32 bytes, and how long it takes says nothing of how much of the key was right. No key, or an empty one, is none.
 */
export async function sameKey(given, key) {
  if (!given || !key) return false;
  const [a, b] = await Promise.all([given, key].map(async (it) => new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(it)))));
  let differ = 0;
  for (let i = 0; i < a.length; i++) differ |= a[i] ^ b[i];
  return differ === 0;
}

/**
 * The key a [network]'s reports of [kind] are counted under on [day]: an HMAC-SHA256 of all three with [secret]. It
 * can't be traced back to the network without the secret, and it is another one each day.
 */
export async function networkDayKey(secret, day, kind, network) {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const mac = await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(`${day}\n${kind}\n${network}`));
  return Array.from(new Uint8Array(mac), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

/** The report in [text], with only what a report has, or null when it isn't one. */
export function readReport(text) {
  let json;
  try {
    json = JSON.parse(text);
  } catch {
    return null;
  }
  if (!isObject(json)) return null;
  const version = textOf(json.version, LIMITS.version);
  if (!version) return null;
  const song = json.song === undefined || json.song === null ? null : json.song;
  if (song !== null && !isObject(song)) return null;
  const report = {
    version,
    android: textOf(json.android, LIMITS.android),
    comment: textOf(json.comment, LIMITS.comment, LINES),
    // A problem it doesn't know is one the user sent, as far as it can tell.
    problem: PROBLEMS.has(json.problem) || json.problem === WRONG_READING ? json.problem : null,
    title: null, artist: null, app: null, timed: null, synced: null, sung: null, lengthMs: null, source: null, timing: null,
    appPackage: null, speed: null, leadMs: null, earlyMs: null, timingLog: null, recording: null,
    line: null, word: null, shown: null, reader: null, language: null, right: null,
    id: typeof json.id === "string" && REPORT_ID.test(json.id) ? json.id : null,
  };
  if (report.problem === WRONG_READING && !readingOf(json.reading, song, report)) return null;
  if (song) {
    report.title = textOf(song.title, LIMITS.title);
    report.artist = textOf(song.artist, LIMITS.artist);
    if (!report.title || !report.artist) return null;
    report.app = textOf(song.app, LIMITS.app);
    report.timed = flag(song.timed);
    report.synced = flag(song.synced);
    report.sung = flag(song.sung);
    report.lengthMs = wholeMs(song.lengthMs);
    report.source = textOf(song.source, LIMITS.source);
    // What a report about the words' timing adds: which app was followed, and how it went. Old apps send none.
    const appPackage = textOf(song.appPackage, LIMITS.appPackage);
    report.appPackage = appPackage !== null && PACKAGE.test(appPackage) ? appPackage : null;
    report.speed = speedOf(song.speed);
    report.leadMs = signedMs(song.leadMs);
    report.earlyMs = signedMs(song.earlyMs);
    report.timingLog = textOf(song.log, LIMITS.log, LINES);
    // Which recording the timing was kept for, as the app named it: "SPOTIFY:id", or the app's own "pkg:id".
    report.recording = textOf(song.recording, LIMITS.recording);
    const timing = timingOf(song.timing);
    if (timing === undefined) return null;
    report.timing = timing;
  }
  return report;
}

/**
 * The wrong reading in [value] put in [report]: the line, the word, the reading shown, what read it, its
 * script and the right one when the user said it. False when it isn't one: a song, a word and a reading are a must.
 */
function readingOf(value, song, report) {
  if (!song || !isObject(value)) return false;
  report.line = textOf(value.line, LIMITS.line);
  report.word = textOf(value.word, LIMITS.word);
  report.shown = textOf(value.shown, LIMITS.shown);
  report.reader = matching(textOf(value.reader, LIMITS.reader), READER);
  report.language = matching(textOf(value.language, LIMITS.language), LANGUAGE);
  report.right = textOf(value.right, LIMITS.right);
  return report.word !== null && report.shown !== null;
}

/** [text] when it's [pattern], or null. */
function matching(text, pattern) {
  return text !== null && pattern.test(text) ? text : null;
}

function isObject(value) {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** Says [textOf] keeps a text's line breaks: only a comment and the timing log have more than one line. */
const LINES = true;

/** A line break, however it's written. */
const BREAK = /\r\n?|[\n\u2028\u2029]/g;

/**
 * What's never kept: control characters, which can move a terminal's cursor, change its colors or its title when
 * a report is printed, and the marks that turn the direction of the text after them around. Only "\n" stays, as
 * every line break is made one, or a space, before.
 */
const UNSEEN = /[\u0000-\u0009\u000b-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g;

/**
 * [value] as text up to [max] characters, or null when it isn't text or is blank. A tab is a space, and so is a
 * line break, unless the text keeps its [lines]; then every break is "\n".
 */
function textOf(value, max, lines = false) {
  if (typeof value !== "string") return null;
  const trimmed = value.replace(BREAK, lines ? "\n" : " ").replace(/\t/g, " ").replace(UNSEEN, "").trim();
  return trimmed ? Array.from(trimmed).slice(0, max).join("") : null;
}

function flag(value) {
  return typeof value === "boolean" ? Number(value) : null;
}

/** [value] as milliseconds, when it's a whole number a song could last or be at. */
function wholeMs(value) {
  return Number.isInteger(value) && value >= 0 && value <= 24 * 60 * 60 * 1000 ? value : null;
}

/** [value] as milliseconds, before or after: a whole number no more than a day off. */
function signedMs(value) {
  return Number.isInteger(value) && Math.abs(value) <= 24 * 60 * 60 * 1000 ? value : null;
}

/** [value] as a playback speed in hundredths, when it's one a player could have. */
function speedOf(value) {
  return typeof value === "number" && value > 0 && value <= 16 ? Math.round(value * 100) / 100 : null;
}

/**
 * The first [MAX_POINTS] lines put in time by hand, as JSON, each with where the words had it and where it's
 * heard: null when there are none, undefined when they aren't lines put in time.
 */
function timingOf(value) {
  if (value === undefined || value === null) return null;
  if (!Array.isArray(value)) return undefined;
  const points = [];
  for (const point of value.slice(0, MAX_POINTS)) {
    if (!isObject(point)) return undefined;
    const timedMs = wholeMs(point.timedMs);
    const heardMs = signedMs(point.heardMs);
    if (timedMs === null || heardMs === null) return undefined;
    points.push({ line: textOf(point.line, LIMITS.line), timedMs, heardMs });
  }
  return points.length ? JSON.stringify(points) : null;
}
