-- Run manually in Trino after generation. First query returns eight tables.
SHOW TABLES FROM lake.shooter;

-- File statistics without reading 10 GB of row data.
SELECT count(*) AS file_count, sum(record_count) AS event_count,
       round(sum(file_size_in_bytes) / 1000000000.0, 3) AS gb
FROM lake.shooter."fact_events$files" WHERE content = 0;

-- Expected 0: sessions referencing non-existing users or predating registration.
SELECT count(*) AS invalid_sessions
FROM lake.shooter.fact_sessions s
LEFT JOIN lake.shooter.dim_users u ON s.user_id = u.user_id
WHERE u.user_id IS NULL OR s.started_at < u.registered_at
   OR (s.ended_at IS NOT NULL AND s.ended_at <= s.started_at);

-- Expected 0: duplicate match participations.
SELECT count(*) AS duplicate_pairs FROM (
    SELECT match_id, user_id FROM lake.shooter.fact_match_players
    GROUP BY match_id, user_id HAVING count(*) > 1
);

-- Expected 0: inconsistent payments.
SELECT count(*) AS invalid_payments FROM lake.shooter.fact_payments
WHERE amount_usd <= 0 OR (is_refunded AND (refunded_at IS NULL OR refunded_at < paid_at))
   OR (NOT is_refunded AND refunded_at IS NOT NULL);

-- Show sample events and Iceberg snapshot metadata.
SELECT * FROM lake.shooter.fact_events LIMIT 5;
SELECT committed_at, snapshot_id, operation FROM lake.shooter."fact_events$snapshots" ORDER BY committed_at DESC LIMIT 10;
