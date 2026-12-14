-- On an existing database with report_counts, run once, then run limits.sql before deploying the Worker.
-- The old Worker can still read and write with the new triggers. Running this again stops at the duplicate column.
ALTER TABLE report_counts ADD COLUMN extra_bytes INTEGER NOT NULL DEFAULT 0;
