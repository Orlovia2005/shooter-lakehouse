-- KFU Metrics Specification, adapted to Trino SQL / Iceberg v2.
CREATE SCHEMA IF NOT EXISTS lake.shooter WITH (location = 's3://warehouse/shooter/');

CREATE TABLE IF NOT EXISTS lake.shooter.dim_users (
    user_id BIGINT COMMENT 'ID игрока, логический ключ',
    registered_at TIMESTAMP(6) COMMENT 'Регистрация UTC',
    platform VARCHAR COMMENT 'pc / ps / xbox / mobile',
    country VARCHAR COMMENT 'ISO 3166-1 alpha-2',
    install_source VARCHAR COMMENT 'organic / ads / referral',
    campaign_id VARCHAR COMMENT 'NULL для органики',
    is_bot BOOLEAN,
    is_test BOOLEAN
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD');

CREATE TABLE IF NOT EXISTS lake.shooter.fact_sessions (
    session_id VARCHAR,
    user_id BIGINT,
    started_at TIMESTAMP(6),
    ended_at TIMESTAMP(6) COMMENT 'NULL для открытой сессии',
    platform VARCHAR,
    app_version VARCHAR
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD', partitioning = ARRAY['day(started_at)']);

CREATE TABLE IF NOT EXISTS lake.shooter.fact_events (
    event_id VARCHAR COMMENT 'Логический ключ дедупликации',
    event_ts TIMESTAMP(6),
    user_id BIGINT,
    session_id VARCHAR,
    event_name VARCHAR,
    app_version VARCHAR,
    platform VARCHAR,
    props MAP(VARCHAR, VARCHAR)
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD', partitioning = ARRAY['day(event_ts)']);

CREATE TABLE IF NOT EXISTS lake.shooter.fact_matches (
    match_id VARCHAR,
    mode VARCHAR,
    "map" VARCHAR,
    region VARCHAR,
    started_at TIMESTAMP(6),
    ended_at TIMESTAMP(6)
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD', partitioning = ARRAY['day(started_at)']);

CREATE TABLE IF NOT EXISTS lake.shooter.fact_match_players (
    match_id VARCHAR,
    user_id BIGINT,
    match_started_at TIMESTAMP(6),
    mode VARCHAR,
    kills INTEGER,
    deaths INTEGER,
    assists INTEGER,
    damage INTEGER,
    is_win BOOLEAN,
    queue_time_sec INTEGER,
    left_early BOOLEAN,
    skill_rating INTEGER
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD', partitioning = ARRAY['day(match_started_at)']);

CREATE TABLE IF NOT EXISTS lake.shooter.fact_payments (
    payment_id VARCHAR,
    user_id BIGINT,
    paid_at TIMESTAMP(6),
    amount_usd DECIMAL(12,2),
    product_id VARCHAR,
    is_refunded BOOLEAN,
    refunded_at TIMESTAMP(6)
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD', partitioning = ARRAY['month(paid_at)']);

CREATE TABLE IF NOT EXISTS lake.shooter.agg_user_daily (
    dt DATE,
    user_id BIGINT,
    sessions_cnt INTEGER,
    playtime_sec BIGINT,
    matches_cnt INTEGER,
    kills INTEGER,
    deaths INTEGER,
    wins INTEGER,
    revenue_usd DECIMAL(12,2)
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD', partitioning = ARRAY['month(dt)']);

-- Eighth table: extension to specification, populated in next stage.
CREATE TABLE IF NOT EXISTS lake.shooter.agg_metrics_daily (
    dt DATE,
    dau BIGINT,
    wau BIGINT,
    mau BIGINT,
    stickiness DOUBLE,
    new_users BIGINT,
    sessions_per_dau DOUBLE,
    avg_session_length DOUBLE COMMENT 'Seconds',
    playtime_per_dau DOUBLE COMMENT 'Seconds',
    matches_per_dau DOUBLE,
    revenue DECIMAL(18,2),
    payers BIGINT,
    paying_share DOUBLE,
    arpdau DOUBLE,
    arppu DOUBLE
) WITH (format = 'PARQUET', format_version = 2, compression_codec = 'ZSTD');
