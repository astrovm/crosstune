-- What keeps the reports table from being filled, by many senders or one: the bytes of each kind of report it holds,
-- how many of each kind came each day, their extra bytes, how many each network sent today, and refusals.
-- Nothing here says who sent a report. Run after schema.sql on a new database. On an existing one, run after
-- migrations/0002_daily_bytes.sql and before deploying the Worker that uses it, from report/:
--   npx wrangler d1 execute crosstune-reports --remote --file limits.sql
-- Running it again changes nothing but the counts, which it takes again from the table, and the triggers, which it
-- makes again as they are here, so a column added to the reports is counted once this runs after it.
--
-- Editing reports by hand: the triggers below keep the counts exact for INSERT, DELETE and UPDATE. Never use
-- REPLACE (or INSERT OR REPLACE): it deletes a row without its trigger, and the counts drift. After any other
-- edit the triggers don't see, run this file again.

-- The triggers below count report_id, which migrations/0001_report_id.sql adds. Without it, this stops here, before
-- any trigger is dropped, so the ones there keep counting: run that migration first.
SELECT report_id FROM reports LIMIT 0;

-- When each report came in, in order: the daily clear-out finds the old ones here, and the counts start from it.
CREATE INDEX IF NOT EXISTS reports_at ON reports (at);

-- Each kind has one row for its bytes in the table ('bytes:user'), and one for the number of reports and extra
-- bytes on a UTC day ('2026-11-11:user'). As in worker.js, each place covers 250 bytes for user and found, 200
-- for kept. Only the excess spends that day's extra room. A report counts the bytes of each value, the id twice
-- since it has an index, and 64 for the row. The network count stays unchanged.
CREATE TABLE IF NOT EXISTS report_counts (
  key TEXT PRIMARY KEY, n INTEGER NOT NULL, extra_bytes INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;

-- On an existing database, run migrations/0002_daily_bytes.sql first. Stop before dropping any trigger otherwise.
SELECT extra_bytes FROM report_counts LIMIT 0;

DROP TRIGGER IF EXISTS report_counted;
CREATE TRIGGER report_counted AFTER INSERT ON reports BEGIN
  INSERT INTO report_counts (key, n, extra_bytes)
  SELECT prefix || kind, CASE WHEN daily THEN 1 ELSE size END,
         CASE WHEN daily THEN max(0, size - CASE kind WHEN 'kept' THEN 200 ELSE 250 END) ELSE 0 END
  FROM (SELECT CASE WHEN NEW.problem = 'kept_timing' THEN 'kept' WHEN NEW.problem IN ('no_lyrics', 'no_timing', 'timed_by_hand', 'sung_off', 'no_chords') THEN 'found' ELSE 'user' END AS kind, (64 + length(CAST(NEW.at AS BLOB)) + length(CAST(NEW.version AS BLOB)) + coalesce(length(CAST(NEW.android AS BLOB)), 0) + coalesce(length(CAST(NEW.title AS BLOB)), 0) + coalesce(length(CAST(NEW.artist AS BLOB)), 0) + coalesce(length(CAST(NEW.app AS BLOB)), 0) + coalesce(length(CAST(NEW.timed AS BLOB)), 0) + coalesce(length(CAST(NEW.synced AS BLOB)), 0) + coalesce(length(CAST(NEW.sung AS BLOB)), 0) + coalesce(length(CAST(NEW.length_ms AS BLOB)), 0) + coalesce(length(CAST(NEW.source AS BLOB)), 0) + coalesce(length(CAST(NEW.timing AS BLOB)), 0) + coalesce(length(CAST(NEW.comment AS BLOB)), 0) + coalesce(length(CAST(NEW.problem AS BLOB)), 0) + coalesce(length(CAST(NEW.app_package AS BLOB)), 0) + coalesce(length(CAST(NEW.speed AS BLOB)), 0) + coalesce(length(CAST(NEW.lead_ms AS BLOB)), 0) + coalesce(length(CAST(NEW.early_ms AS BLOB)), 0) + coalesce(length(CAST(NEW.timing_log AS BLOB)), 0) + coalesce(length(CAST(NEW.recording AS BLOB)), 0) + coalesce(length(CAST(NEW.lyric_line AS BLOB)), 0) + coalesce(length(CAST(NEW.word AS BLOB)), 0) + coalesce(length(CAST(NEW.reading_shown AS BLOB)), 0) + coalesce(length(CAST(NEW.reader AS BLOB)), 0) + coalesce(length(CAST(NEW.language AS BLOB)), 0) + coalesce(length(CAST(NEW.right_reading AS BLOB)), 0) + 2 * coalesce(length(CAST(NEW.report_id AS BLOB)), 0)) AS size)
  CROSS JOIN (SELECT 'bytes:' AS prefix, 0 AS daily UNION ALL SELECT date(NEW.at) || ':', 1)
  WHERE true ON CONFLICT (key) DO UPDATE SET n = n + excluded.n, extra_bytes = extra_bytes + excluded.extra_bytes;
END;

DROP TRIGGER IF EXISTS report_uncounted;
CREATE TRIGGER report_uncounted AFTER DELETE ON reports BEGIN
  UPDATE report_counts
  SET n = n - CASE WHEN key = 'bytes:' || kind THEN size ELSE 1 END,
      extra_bytes = extra_bytes - CASE WHEN key = 'bytes:' || kind THEN 0 ELSE max(0, size - CASE kind WHEN 'kept' THEN 200 ELSE 250 END) END
  FROM (SELECT CASE WHEN OLD.problem = 'kept_timing' THEN 'kept' WHEN OLD.problem IN ('no_lyrics', 'no_timing', 'timed_by_hand', 'sung_off', 'no_chords') THEN 'found' ELSE 'user' END AS kind, (64 + length(CAST(OLD.at AS BLOB)) + length(CAST(OLD.version AS BLOB)) + coalesce(length(CAST(OLD.android AS BLOB)), 0) + coalesce(length(CAST(OLD.title AS BLOB)), 0) + coalesce(length(CAST(OLD.artist AS BLOB)), 0) + coalesce(length(CAST(OLD.app AS BLOB)), 0) + coalesce(length(CAST(OLD.timed AS BLOB)), 0) + coalesce(length(CAST(OLD.synced AS BLOB)), 0) + coalesce(length(CAST(OLD.sung AS BLOB)), 0) + coalesce(length(CAST(OLD.length_ms AS BLOB)), 0) + coalesce(length(CAST(OLD.source AS BLOB)), 0) + coalesce(length(CAST(OLD.timing AS BLOB)), 0) + coalesce(length(CAST(OLD.comment AS BLOB)), 0) + coalesce(length(CAST(OLD.problem AS BLOB)), 0) + coalesce(length(CAST(OLD.app_package AS BLOB)), 0) + coalesce(length(CAST(OLD.speed AS BLOB)), 0) + coalesce(length(CAST(OLD.lead_ms AS BLOB)), 0) + coalesce(length(CAST(OLD.early_ms AS BLOB)), 0) + coalesce(length(CAST(OLD.timing_log AS BLOB)), 0) + coalesce(length(CAST(OLD.recording AS BLOB)), 0) + coalesce(length(CAST(OLD.lyric_line AS BLOB)), 0) + coalesce(length(CAST(OLD.word AS BLOB)), 0) + coalesce(length(CAST(OLD.reading_shown AS BLOB)), 0) + coalesce(length(CAST(OLD.reader AS BLOB)), 0) + coalesce(length(CAST(OLD.language AS BLOB)), 0) + coalesce(length(CAST(OLD.right_reading AS BLOB)), 0) + 2 * coalesce(length(CAST(OLD.report_id AS BLOB)), 0)) AS size)
  WHERE key IN ('bytes:' || kind, date(OLD.at) || ':' || kind);
END;

-- A report changed: taken off as it was, and counted as it is now, so a day, a kind or a size changed by hand moves.
DROP TRIGGER IF EXISTS report_recounted;
CREATE TRIGGER report_recounted AFTER UPDATE ON reports BEGIN
  UPDATE report_counts
  SET n = n - CASE WHEN key = 'bytes:' || kind THEN size ELSE 1 END,
      extra_bytes = extra_bytes - CASE WHEN key = 'bytes:' || kind THEN 0 ELSE max(0, size - CASE kind WHEN 'kept' THEN 200 ELSE 250 END) END
  FROM (SELECT CASE WHEN OLD.problem = 'kept_timing' THEN 'kept' WHEN OLD.problem IN ('no_lyrics', 'no_timing', 'timed_by_hand', 'sung_off', 'no_chords') THEN 'found' ELSE 'user' END AS kind, (64 + length(CAST(OLD.at AS BLOB)) + length(CAST(OLD.version AS BLOB)) + coalesce(length(CAST(OLD.android AS BLOB)), 0) + coalesce(length(CAST(OLD.title AS BLOB)), 0) + coalesce(length(CAST(OLD.artist AS BLOB)), 0) + coalesce(length(CAST(OLD.app AS BLOB)), 0) + coalesce(length(CAST(OLD.timed AS BLOB)), 0) + coalesce(length(CAST(OLD.synced AS BLOB)), 0) + coalesce(length(CAST(OLD.sung AS BLOB)), 0) + coalesce(length(CAST(OLD.length_ms AS BLOB)), 0) + coalesce(length(CAST(OLD.source AS BLOB)), 0) + coalesce(length(CAST(OLD.timing AS BLOB)), 0) + coalesce(length(CAST(OLD.comment AS BLOB)), 0) + coalesce(length(CAST(OLD.problem AS BLOB)), 0) + coalesce(length(CAST(OLD.app_package AS BLOB)), 0) + coalesce(length(CAST(OLD.speed AS BLOB)), 0) + coalesce(length(CAST(OLD.lead_ms AS BLOB)), 0) + coalesce(length(CAST(OLD.early_ms AS BLOB)), 0) + coalesce(length(CAST(OLD.timing_log AS BLOB)), 0) + coalesce(length(CAST(OLD.recording AS BLOB)), 0) + coalesce(length(CAST(OLD.lyric_line AS BLOB)), 0) + coalesce(length(CAST(OLD.word AS BLOB)), 0) + coalesce(length(CAST(OLD.reading_shown AS BLOB)), 0) + coalesce(length(CAST(OLD.reader AS BLOB)), 0) + coalesce(length(CAST(OLD.language AS BLOB)), 0) + coalesce(length(CAST(OLD.right_reading AS BLOB)), 0) + 2 * coalesce(length(CAST(OLD.report_id AS BLOB)), 0)) AS size)
  WHERE key IN ('bytes:' || kind, date(OLD.at) || ':' || kind);
  INSERT INTO report_counts (key, n, extra_bytes)
  SELECT prefix || kind, CASE WHEN daily THEN 1 ELSE size END,
         CASE WHEN daily THEN max(0, size - CASE kind WHEN 'kept' THEN 200 ELSE 250 END) ELSE 0 END
  FROM (SELECT CASE WHEN NEW.problem = 'kept_timing' THEN 'kept' WHEN NEW.problem IN ('no_lyrics', 'no_timing', 'timed_by_hand', 'sung_off', 'no_chords') THEN 'found' ELSE 'user' END AS kind, (64 + length(CAST(NEW.at AS BLOB)) + length(CAST(NEW.version AS BLOB)) + coalesce(length(CAST(NEW.android AS BLOB)), 0) + coalesce(length(CAST(NEW.title AS BLOB)), 0) + coalesce(length(CAST(NEW.artist AS BLOB)), 0) + coalesce(length(CAST(NEW.app AS BLOB)), 0) + coalesce(length(CAST(NEW.timed AS BLOB)), 0) + coalesce(length(CAST(NEW.synced AS BLOB)), 0) + coalesce(length(CAST(NEW.sung AS BLOB)), 0) + coalesce(length(CAST(NEW.length_ms AS BLOB)), 0) + coalesce(length(CAST(NEW.source AS BLOB)), 0) + coalesce(length(CAST(NEW.timing AS BLOB)), 0) + coalesce(length(CAST(NEW.comment AS BLOB)), 0) + coalesce(length(CAST(NEW.problem AS BLOB)), 0) + coalesce(length(CAST(NEW.app_package AS BLOB)), 0) + coalesce(length(CAST(NEW.speed AS BLOB)), 0) + coalesce(length(CAST(NEW.lead_ms AS BLOB)), 0) + coalesce(length(CAST(NEW.early_ms AS BLOB)), 0) + coalesce(length(CAST(NEW.timing_log AS BLOB)), 0) + coalesce(length(CAST(NEW.recording AS BLOB)), 0) + coalesce(length(CAST(NEW.lyric_line AS BLOB)), 0) + coalesce(length(CAST(NEW.word AS BLOB)), 0) + coalesce(length(CAST(NEW.reading_shown AS BLOB)), 0) + coalesce(length(CAST(NEW.reader AS BLOB)), 0) + coalesce(length(CAST(NEW.language AS BLOB)), 0) + coalesce(length(CAST(NEW.right_reading AS BLOB)), 0) + 2 * coalesce(length(CAST(NEW.report_id AS BLOB)), 0)) AS size)
  CROSS JOIN (SELECT 'bytes:' AS prefix, 0 AS daily UNION ALL SELECT date(NEW.at) || ':', 1)
  WHERE true ON CONFLICT (key) DO UPDATE SET n = n + excluded.n, extra_bytes = extra_bytes + excluded.extra_bytes;
END;

-- Rebuild the totals and the two dates the Worker can still ask for, including reports from before these limits.
UPDATE report_counts SET n = 0, extra_bytes = 0;
WITH sizes AS (
  SELECT at, CASE WHEN problem = 'kept_timing' THEN 'kept' WHEN problem IN ('no_lyrics', 'no_timing', 'timed_by_hand', 'sung_off', 'no_chords') THEN 'found' ELSE 'user' END AS kind, (64 + length(CAST(at AS BLOB)) + length(CAST(version AS BLOB)) + coalesce(length(CAST(android AS BLOB)), 0) + coalesce(length(CAST(title AS BLOB)), 0) + coalesce(length(CAST(artist AS BLOB)), 0) + coalesce(length(CAST(app AS BLOB)), 0) + coalesce(length(CAST(timed AS BLOB)), 0) + coalesce(length(CAST(synced AS BLOB)), 0) + coalesce(length(CAST(sung AS BLOB)), 0) + coalesce(length(CAST(length_ms AS BLOB)), 0) + coalesce(length(CAST(source AS BLOB)), 0) + coalesce(length(CAST(timing AS BLOB)), 0) + coalesce(length(CAST(comment AS BLOB)), 0) + coalesce(length(CAST(problem AS BLOB)), 0) + coalesce(length(CAST(app_package AS BLOB)), 0) + coalesce(length(CAST(speed AS BLOB)), 0) + coalesce(length(CAST(lead_ms AS BLOB)), 0) + coalesce(length(CAST(early_ms AS BLOB)), 0) + coalesce(length(CAST(timing_log AS BLOB)), 0) + coalesce(length(CAST(recording AS BLOB)), 0) + coalesce(length(CAST(lyric_line AS BLOB)), 0) + coalesce(length(CAST(word AS BLOB)), 0) + coalesce(length(CAST(reading_shown AS BLOB)), 0) + coalesce(length(CAST(reader AS BLOB)), 0) + coalesce(length(CAST(language AS BLOB)), 0) + coalesce(length(CAST(right_reading AS BLOB)), 0) + 2 * coalesce(length(CAST(report_id AS BLOB)), 0)) AS size FROM reports
)
INSERT INTO report_counts (key, n, extra_bytes)
SELECT * FROM (
  SELECT 'bytes:' || kind, sum(size), 0 FROM sizes GROUP BY kind
  UNION ALL
  SELECT date(at) || ':' || kind, count(*), sum(max(0, size - CASE kind WHEN 'kept' THEN 200 ELSE 250 END))
  FROM sizes WHERE at >= date('now', '-1 day') GROUP BY date(at), kind
)
WHERE true ON CONFLICT (key) DO UPDATE SET n = excluded.n, extra_bytes = excluded.extra_bytes;

-- How many reports of each kind came today from a network: an IPv4 /24, or an IPv6 /48. Each is under a key that is a
-- keyed hash (HMAC-SHA256) of the day, the kind and the network, with a secret only the Worker holds (NETWORK_KEY).
-- Without the secret, the key can't be traced back to the network; it is another one each day, and the daily
-- clear-out deletes past days.
CREATE TABLE IF NOT EXISTS network_days (key TEXT PRIMARY KEY, day TEXT NOT NULL, n INTEGER NOT NULL) WITHOUT ROWID;

-- How many reports were turned away each day ('2026-11-11', UTC), why and of what kind: 'network:user' (its network
-- sent its day's), 'day_full:user' (that kind's places or extra bytes are used up, or only what's kept for a
-- network's first of the day is left and its network sent one), 'kept_full:user' (that kind's share of the
-- table is), and 'no_key' (the Worker has no NETWORK_KEY). reports.py's triage shows them. The Worker counts up to
-- 100 missing-key errors a day and 1000 refusals per other reason, so a flood costs a write a refusal only until then.
CREATE TABLE IF NOT EXISTS refusals (day TEXT NOT NULL, why TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (day, why)) WITHOUT ROWID;
