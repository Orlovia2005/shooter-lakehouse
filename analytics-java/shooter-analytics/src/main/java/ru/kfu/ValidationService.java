package ru.kfu;

import java.sql.*;

public class ValidationService {

    private final TrinoService trino;

    private int passed = 0;
    private int failed = 0;

    public ValidationService(TrinoService trino) {
        this.trino = trino;
    }

    private void check(String name, String sql)
            throws SQLException {

        try (
                Connection connection = trino.connect();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)
        ) {
            if (!result.next()) {
                throw new SQLException("Нет результата проверки");
            }

            long errors = result.getLong(1);

            if (errors == 0) {
                passed++;
                System.out.println("[OK] " + name);
            } else {
                failed++;
                System.out.println(
                        "[ERROR] " + name
                                + ": " + errors
                );
            }
        }
    }

    public void validate() throws SQLException {

        passed = 0;
        failed = 0;

        System.out.println("Проверка данных...");

        validateSourceData();
        validateAggregations();
        validateMetrics();

        System.out.println();
        System.out.println("Проверка завершена");
        System.out.println("Успешно: " + passed);
        System.out.println("Ошибок: " + failed);
        if (failed > 0) {
            throw new SQLException("Data validation failed: " + failed);
        }
    }
    private void validateSourceData() throws SQLException {

        check("Дубликаты пользователей", """
            SELECT COUNT(*)
            FROM (
                SELECT user_id
                FROM dim_users
                GROUP BY user_id
                HAVING COUNT(*) > 1
            ) t
            """);

        check("Сессии несуществующих игроков", """
            SELECT COUNT(*)
            FROM fact_sessions s
            LEFT JOIN dim_users u
                ON s.user_id = u.user_id
            WHERE u.user_id IS NULL
            """);

        check("Некорректная длительность сессий", """
            SELECT COUNT(*)
            FROM fact_sessions
            WHERE ended_at < started_at
            """);
    }
    private void validateAggregations() throws SQLException {

        check("Дубликаты в agg_user_daily", """
            SELECT COUNT(*)
            FROM (
                SELECT dt, user_id
                FROM agg_user_daily
                GROUP BY dt, user_id
                HAVING COUNT(*) > 1
            ) t
            """);

        check("Боты и тестовые аккаунты в витрине", """
            SELECT COUNT(*)
            FROM agg_user_daily a
            JOIN dim_users u
                ON a.user_id = u.user_id
            WHERE u.is_bot = true
                OR u.is_test = true
            """);

        check("Дубликаты в agg_metrics_daily", """
            SELECT COUNT(*)
            FROM (
                SELECT dt
                FROM agg_metrics_daily
                GROUP BY dt
                HAVING COUNT(*) > 1
            ) t
            """);

        check("Соответствие DAU исходным сессиям", """
            WITH actual AS (
                SELECT
                    CAST(s.started_at AS DATE) AS dt,
                    COUNT(DISTINCT s.user_id) AS dau
                FROM fact_sessions s
                JOIN dim_users u
                    ON s.user_id = u.user_id
                WHERE u.is_bot = false
                    AND u.is_test = false
                GROUP BY CAST(s.started_at AS DATE)
            )

            SELECT COUNT(*)
            FROM actual a
            FULL JOIN agg_metrics_daily m
                ON a.dt = m.dt
            WHERE m.dt IS NULL
                OR COALESCE(a.dau, 0)
                    IS DISTINCT FROM m.dau
            """);
    }
    private void validateMetrics() throws SQLException {

        check("DAU <= WAU <= MAU", """
            SELECT COUNT(*)
            FROM agg_metrics_daily
            WHERE dau > wau
                OR wau > mau
                OR dau < 0
            """);

        check("Диапазон Stickiness", """
            SELECT COUNT(*)
            FROM agg_metrics_daily
            WHERE stickiness < 0
                OR stickiness > 100
            """);

        check("Диапазон Paying Share", """
            SELECT COUNT(*)
            FROM agg_metrics_daily
            WHERE paying_share < 0
                OR paying_share > 100
            """);

        check("Формула вовлеченности", """
            SELECT COUNT(*)
            FROM agg_metrics_daily
            WHERE dau > 0
                AND (
                    playtime_per_dau IS NULL
                    OR sessions_per_dau IS NULL
                    OR avg_session_length IS NULL
                    OR ABS(
                        playtime_per_dau -
                        sessions_per_dau * avg_session_length
                    ) > 0.001
                )
            """);

        check("Формула монетизации", """
            SELECT COUNT(*)
            FROM agg_metrics_daily
            WHERE payers > 0
                AND (
                    arpdau IS NULL
                    OR paying_share IS NULL
                    OR arppu IS NULL
                    OR ABS(
                        arpdau -
                        paying_share / 100.0 * arppu
                    ) > 0.001
                )
            """);
    }
}