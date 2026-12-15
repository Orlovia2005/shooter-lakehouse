package ru.kfu;

import java.sql.SQLException;

public class AggregationService {

    private final TrinoService trino;

    public AggregationService(TrinoService trino) {
        this.trino = trino;
    }

    public void buildUserDaily() throws SQLException {

        System.out.println("Сборка agg_user_daily...");

        trino.execute("TRUNCATE TABLE agg_user_daily");

        trino.execute("""
                INSERT INTO agg_user_daily (
                    dt,
                    user_id,
                    sessions_cnt,
                    playtime_sec,
                    matches_cnt,
                    kills,
                    deaths,
                    wins,
                    revenue_usd
                )

                WITH sessions AS (
                    SELECT
                        CAST(started_at AS DATE) AS dt,
                        user_id,
                        COUNT(*) AS sessions_cnt,
                        COALESCE(SUM(
                            date_diff('second', started_at, ended_at)
                        ), 0) AS playtime_sec
                    FROM fact_sessions
                    GROUP BY CAST(started_at AS DATE), user_id
                ),

                matches AS (
                    SELECT
                        CAST(match_started_at AS DATE) AS dt,
                        user_id,
                        COUNT(*) AS matches_cnt,
                        SUM(kills) AS kills,
                        SUM(deaths) AS deaths,
                        COUNT_IF(is_win) AS wins
                    FROM fact_match_players
                    GROUP BY CAST(match_started_at AS DATE), user_id
                ),

                payments AS (
                    SELECT
                        CAST(paid_at AS DATE) AS dt,
                        user_id,
                        SUM(amount_usd) AS revenue_usd
                    FROM fact_payments
                    WHERE is_refunded = false
                    GROUP BY CAST(paid_at AS DATE), user_id
                )

                SELECT
                    s.dt,
                    s.user_id,
                    CAST(s.sessions_cnt AS INTEGER),
                    s.playtime_sec,
                    CAST(COALESCE(m.matches_cnt, 0) AS INTEGER),
                    CAST(COALESCE(m.kills, 0) AS INTEGER),
                    CAST(COALESCE(m.deaths, 0) AS INTEGER),
                    CAST(COALESCE(m.wins, 0) AS INTEGER),
                    CAST(COALESCE(p.revenue_usd, 0) AS DECIMAL(12,2))

                FROM sessions s

                JOIN dim_users u
                    ON s.user_id = u.user_id

                LEFT JOIN matches m
                    ON s.user_id = m.user_id
                    AND s.dt = m.dt

                LEFT JOIN payments p
                    ON s.user_id = p.user_id
                    AND s.dt = p.dt

                WHERE u.is_bot = false
                    AND u.is_test = false
                """);

        System.out.println("Витрина успешно сформирована!");
    }
    public void buildMetricsDaily() throws SQLException {

        System.out.println("Сборка agg_metrics_daily...");

        trino.execute("TRUNCATE TABLE agg_metrics_daily");

        trino.execute("""
            INSERT INTO agg_metrics_daily (
                dt,
                dau,
                wau,
                mau,
                stickiness,
                new_users,
                sessions_per_dau,
                avg_session_length,
                playtime_per_dau,
                matches_per_dau,
                revenue,
                payers,
                paying_share,
                arpdau,
                arppu
            )

            WITH bounds AS (
                SELECT
                    MIN(dt) AS first_day,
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
            ),

            payments AS (
                SELECT DISTINCT
                    CAST(paid_at AS DATE) AS dt,
                    user_id
                FROM fact_payments
            ),

            daily AS (
                SELECT
                    a.dt,
                    SUM(a.sessions_cnt) AS sessions,
                    SUM(a.playtime_sec) AS playtime,
                    SUM(a.matches_cnt) AS matches,
                    SUM(a.revenue_usd) AS revenue,
                    COUNT(DISTINCT p.user_id) AS payers

                FROM agg_user_daily a

                LEFT JOIN payments p
                    ON a.user_id = p.user_id
                    AND a.dt = p.dt

                GROUP BY a.dt
            )

            SELECT
                a.dt,
                a.dau,
                a.wau,
                a.mau,

                100.0 * CAST(a.dau AS DOUBLE)
                    / NULLIF(a.mau, 0),

                COALESCE(n.new_users, 0),

                CAST(COALESCE(d.sessions, 0) AS DOUBLE)
                    / NULLIF(a.dau, 0),

                CAST(COALESCE(d.playtime, 0) AS DOUBLE)
                    / NULLIF(d.sessions, 0),

                CAST(COALESCE(d.playtime, 0) AS DOUBLE)
                    / NULLIF(a.dau, 0),

                CAST(COALESCE(d.matches, 0) AS DOUBLE)
                    / NULLIF(a.dau, 0),

                CAST(
                    COALESCE(d.revenue, 0)
                    AS DECIMAL(18,2)
                ),

                COALESCE(d.payers, 0),

                100.0 * CAST(COALESCE(d.payers, 0) AS DOUBLE)
                    / NULLIF(a.dau, 0),

                CAST(COALESCE(d.revenue, 0) AS DOUBLE)
                    / NULLIF(a.dau, 0),

                CAST(COALESCE(d.revenue, 0) AS DOUBLE)
                    / NULLIF(d.payers, 0)

            FROM audience a

            LEFT JOIN new_users n
                ON a.dt = n.dt

            LEFT JOIN daily d
                ON a.dt = d.dt
            """);

        System.out.println("Витрина agg_metrics_daily сформирована!");
    }
}