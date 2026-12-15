package ru.kfu;

import java.io.IOException;
import java.sql.SQLException;

public class MetricsService {

    private final TrinoService trino;

    public MetricsService(TrinoService trino) {
        this.trino = trino;
    }

    public void audience() throws SQLException, IOException {

        trino.exportCsv("audience.csv", """
                WITH bounds AS (
                    SELECT MIN(dt) AS first_day,
                           MAX(dt) AS last_day
                    FROM agg_user_daily
                ),

                dates AS (
                    SELECT dt
                    FROM bounds
                    CROSS JOIN UNNEST(
                        sequence(first_day, last_day)
                    ) AS t(dt)
                ),

                audience AS (
                    SELECT
                        d.dt,

                        COUNT(DISTINCT a.user_id)
                            FILTER (
                                WHERE a.dt = d.dt
                            ) AS dau,

                        COUNT(DISTINCT a.user_id)
                            FILTER (
                                WHERE a.dt >=
                                    date_add('day', -6, d.dt)
                            ) AS wau,

                        COUNT(DISTINCT a.user_id) AS mau

                    FROM dates d

                    LEFT JOIN agg_user_daily a
                        ON a.dt BETWEEN
                            date_add('day', -29, d.dt)
                            AND d.dt

                    GROUP BY d.dt
                ),

                new_users AS (
                    SELECT
                        CAST(registered_at AS DATE) AS dt,
                        COUNT(*) AS new_users
                    FROM dim_users
                    WHERE is_bot = false
                        AND is_test = false
                    GROUP BY CAST(registered_at AS DATE)
                )

                SELECT
                    a.dt,
                    a.dau,
                    a.wau,
                    a.mau,

                    ROUND(
                        100.0 * a.dau / NULLIF(a.mau, 0),
                        2
                    ) AS stickiness,

                    COALESCE(n.new_users, 0) AS new_users

                FROM audience a

                LEFT JOIN new_users n
                    ON a.dt = n.dt

                ORDER BY a.dt
                """);
    }

    public void retention() throws SQLException, IOException {

        trino.exportCsv("retention.csv", """
                WITH observation AS (
                    SELECT MAX(dt) AS last_day
                    FROM agg_user_daily
                ),

                users AS (
                    SELECT
                        user_id,
                        CAST(registered_at AS DATE) AS cohort_date
                    FROM dim_users
                    WHERE is_bot = false
                        AND is_test = false
                ),

                user_activity AS (
                    SELECT
                        u.user_id,
                        u.cohort_date,

                        ARRAY_AGG(a.dt)
                            FILTER (WHERE a.dt IS NOT NULL)
                            AS active_days,

                        MAX(a.dt) AS last_active

                    FROM users u

                    LEFT JOIN agg_user_daily a
                        ON u.user_id = a.user_id
                        AND a.dt >= u.cohort_date

                    GROUP BY u.user_id, u.cohort_date
                ),

                retention_counts AS (
                    SELECT
                        u.cohort_date,
                        n AS day_number,

                        COUNT(*) AS cohort_size,

                        COUNT_IF(
                            contains(
                                u.active_days,
                                date_add('day', n, u.cohort_date)
                            )
                        ) AS classic_users,

                        COUNT_IF(
                            u.last_active >=
                                date_add('day', n, u.cohort_date)
                        ) AS rolling_users

                    FROM user_activity u

                    CROSS JOIN UNNEST(
                        ARRAY[1, 3, 7, 14, 30]
                    ) AS t(n)

                    CROSS JOIN observation o

                    WHERE date_add(
                        'day', n, u.cohort_date
                    ) <= o.last_day

                    GROUP BY u.cohort_date, n
                )

                SELECT
                    cohort_date,
                    day_number,
                    cohort_size,
                    classic_users,
                    rolling_users,

                    ROUND(
                        100.0 * CAST(classic_users AS DOUBLE)
                        / cohort_size, 2
                    ) AS classic_retention,

                    ROUND(
                        100.0 * CAST(rolling_users AS DOUBLE)
                        / cohort_size, 2
                    ) AS rolling_retention,

                    ROUND(
                        100.0 * (1.0 -
                        CAST(rolling_users AS DOUBLE)
                        / cohort_size), 2
                    ) AS churn

                FROM retention_counts

                ORDER BY cohort_date, day_number
                """);
    }

    public void engagement() throws SQLException, IOException {

        trino.exportCsv("engagement.csv", """
                WITH daily AS (
                    SELECT
                        dt,
                        COUNT(DISTINCT user_id) AS dau,
                        SUM(sessions_cnt) AS sessions,
                        SUM(playtime_sec) AS playtime,
                        SUM(matches_cnt) AS matches
                    FROM agg_user_daily
                    GROUP BY dt
                )

                SELECT
                    dt,
                    dau,
                    sessions,
                    playtime,
                    matches,

                    ROUND(
                        CAST(sessions AS DOUBLE)
                        / NULLIF(dau, 0), 2
                    ) AS sessions_per_dau,

                    ROUND(
                        CAST(playtime AS DOUBLE)
                        / NULLIF(sessions, 0) / 60, 2
                    ) AS avg_session_length_min,

                    ROUND(
                        CAST(playtime AS DOUBLE)
                        / NULLIF(dau, 0) / 60, 2
                    ) AS playtime_per_dau_min,

                    ROUND(
                        CAST(matches AS DOUBLE)
                        / NULLIF(dau, 0), 2
                    ) AS matches_per_dau

                FROM daily

                ORDER BY dt
                """);
    }

    public void playtimeDistribution()
            throws SQLException, IOException {

        trino.exportCsv("playtime_distribution.csv", """
                SELECT
                    CASE
                        WHEN playtime_sec < 300 THEN '0-5 мин'
                        WHEN playtime_sec < 900 THEN '5-15 мин'
                        WHEN playtime_sec < 1800 THEN '15-30 мин'
                        WHEN playtime_sec < 3600 THEN '30-60 мин'
                        WHEN playtime_sec < 7200 THEN '1-2 часа'
                        ELSE '2+ часа'
                    END AS playtime_range,

                    COUNT(*) AS players

                FROM agg_user_daily

                WHERE dt = (
                    SELECT MAX(dt)
                    FROM agg_user_daily
                )

                GROUP BY 1

                ORDER BY MIN(playtime_sec)
                """);
    }

    public void monetization() throws SQLException, IOException {

        trino.exportCsv("monetization.csv", """
                WITH payments AS (
                    SELECT DISTINCT
                        CAST(paid_at AS DATE) AS dt,
                        user_id
                    FROM fact_payments
                ),

                daily AS (
                    SELECT
                        a.dt,
                        COUNT(DISTINCT a.user_id) AS dau,

                        COUNT(DISTINCT p.user_id) AS payers,

                        SUM(a.revenue_usd) AS revenue

                    FROM agg_user_daily a

                    LEFT JOIN payments p
                        ON a.user_id = p.user_id
                        AND a.dt = p.dt

                    GROUP BY a.dt
                )

                SELECT
                    dt,
                    dau,
                    payers,
                    revenue,

                    ROUND(
                        100.0 * CAST(payers AS DOUBLE)
                        / NULLIF(dau, 0), 2
                    ) AS paying_share,

                    ROUND(
                        CAST(revenue AS DOUBLE)
                        / NULLIF(dau, 0), 4
                    ) AS arpdau,

                    ROUND(
                        CAST(revenue AS DOUBLE)
                        / NULLIF(payers, 0), 2
                    ) AS arppu

                FROM daily

                ORDER BY dt
                """);
    }

    public void cohortMonetization()
            throws SQLException, IOException {

        trino.exportCsv("cohort_monetization.csv", """
                WITH observation AS (
                    SELECT MAX(dt) AS last_day
                    FROM agg_user_daily
                ),

                users AS (
                    SELECT
                        user_id,
                        registered_at,
                        CAST(registered_at AS DATE) AS cohort_date
                    FROM dim_users
                    WHERE is_bot = false
                        AND is_test = false
                ),

                cohorts AS (
                    SELECT
                        cohort_date,
                        COUNT(*) AS cohort_size
                    FROM users
                    GROUP BY cohort_date
                ),

                payments AS (
                    SELECT
                        u.cohort_date,
                        u.user_id,

                        date_diff(
                            'day',
                            u.cohort_date,
                            CAST(p.paid_at AS DATE)
                        ) AS day_number,

                        CASE
                            WHEN p.is_refunded = false
                                THEN p.amount_usd
                            ELSE 0
                        END AS revenue

                    FROM fact_payments p

                    JOIN users u
                        ON p.user_id = u.user_id

                    CROSS JOIN observation o

                    WHERE p.paid_at >= u.registered_at
                        AND CAST(p.paid_at AS DATE) <= o.last_day

                        AND date_diff(
                            'day',
                            u.cohort_date,
                            CAST(p.paid_at AS DATE)
                        ) < 30
                ),

                periods AS (
                    SELECT
                        c.cohort_date,
                        c.cohort_size,
                        n AS period_days

                    FROM cohorts c

                    CROSS JOIN UNNEST(
                        sequence(1, 30)
                    ) AS t(n)

                    CROSS JOIN observation o

                    WHERE date_add(
                        'day', n - 1, c.cohort_date
                    ) <= o.last_day
                ),

                totals AS (
                    SELECT
                        c.cohort_date,
                        c.period_days,
                        c.cohort_size,

                        COUNT(DISTINCT p.user_id) AS payers,

                        COALESCE(SUM(p.revenue), 0) AS revenue

                    FROM periods c

                    LEFT JOIN payments p
                        ON c.cohort_date = p.cohort_date
                        AND p.day_number < c.period_days

                    GROUP BY
                        c.cohort_date,
                        c.period_days,
                        c.cohort_size
                )

                SELECT
                    cohort_date,
                    period_days,
                    cohort_size,
                    payers,
                    revenue,

                    ROUND(
                        CAST(revenue AS DOUBLE)
                        / NULLIF(cohort_size, 0), 4
                    ) AS ltv,

                    ROUND(
                        100.0 * CAST(payers AS DOUBLE)
                        / NULLIF(cohort_size, 0), 2
                    ) AS conversion,

                    ROUND(
                        CAST(revenue AS DOUBLE)
                        / NULLIF(payers, 0), 2
                    ) AS arppu

                FROM totals

                ORDER BY cohort_date, period_days
                """);
    }

    public void exportAll() throws SQLException, IOException {

        System.out.println("Экспорт продуктовых метрик...");

        audience();
        retention();
        engagement();
        playtimeDistribution();
        monetization();
        cohortMonetization();

        trino.exportCsv("daily_metrics.csv", """
                SELECT *
                FROM agg_metrics_daily
                ORDER BY dt
                """);

        System.out.println("Экспорт завершен!");
    }
}