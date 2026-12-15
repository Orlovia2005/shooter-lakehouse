package ru.kfu;

import java.sql.*;
import java.util.Arrays;

public class BenchmarkService {
    public void runAll() throws SQLException {

        testPartitioning();

        testAggregation();

        explainAnalyze();
    }
    public void explainAnalyze() throws SQLException {

        System.out.println("\n===== ПЛАН ЗАПРОСА =====");

        trino.query("""
            EXPLAIN ANALYZE
            SELECT SUM(length(event_name))
            FROM fact_events

            WHERE event_ts >=
                TIMESTAMP '2026-10-29 00:00:00'

            AND event_ts <
                TIMESTAMP '2026-10-30 00:00:00'
            """);
    }
    public void testAggregation() throws SQLException {

        double rawTime = benchmark(
                "DAU из исходных данных",
                """
                SELECT COUNT(DISTINCT s.user_id)
                FROM fact_sessions s
    
                JOIN dim_users u
                    ON s.user_id = u.user_id
    
                WHERE s.started_at >=
                    TIMESTAMP '2026-10-29 00:00:00'
    
                AND s.started_at <
                    TIMESTAMP '2026-10-30 00:00:00'
    
                AND u.is_bot = false
                AND u.is_test = false
                """
        );

        double aggregatedTime = benchmark(
                "DAU из готовой витрины",
                """
                SELECT dau
                FROM agg_metrics_daily
                WHERE dt = DATE '2026-10-29'
                """
        );

        System.out.println("\n===== ВИТРИНЫ =====");

        System.out.printf(
                "Исходные данные: %.2f мс%n",
                rawTime
        );

        System.out.printf(
                "Готовая витрина: %.2f мс%n",
                aggregatedTime
        );

        System.out.printf(
                "Ускорение: %.2fx%n",
                rawTime / aggregatedTime
        );
    }
    public void testPartitioning() throws SQLException {

        double fullTime = benchmark(
                "Чтение всех событий",
                """
                SELECT SUM(length(event_name))
                FROM fact_events
                """
        );

        double partitionTime = benchmark(
                "Чтение событий за один день",
                """
                SELECT SUM(length(event_name))
                FROM fact_events
                WHERE event_ts >=
                    TIMESTAMP '2026-10-29 00:00:00'
                AND event_ts <
                    TIMESTAMP '2026-10-30 00:00:00'
                """
        );

        System.out.println("\n===== ПАРТИЦИОНИРОВАНИЕ =====");

        System.out.printf(
                "Все данные: %.2f мс%n",
                fullTime
        );

        System.out.printf(
                "Один день: %.2f мс%n",
                partitionTime
        );

        System.out.printf(
                "Отношение времени: %.2fx%n",
                fullTime / partitionTime
        );
    }
    private final TrinoService trino;

    public BenchmarkService(TrinoService trino) {
        this.trino = trino;
    }

    public double benchmark(String name, String sql)
            throws SQLException {

        double[] times = new double[3];

        System.out.println("\n===== " + name + " =====");

        try (Connection connection = trino.connect()) {

            for (int i = 0; i < times.length; i++) {

                try (Statement statement =
                             connection.createStatement()) {

                    long start = System.nanoTime();

                    String value = "";

                    try (ResultSet result =
                                 statement.executeQuery(sql)) {

                        while (result.next()) {
                            value = result.getString(1);
                        }
                    }

                    long end = System.nanoTime();

                    times[i] =
                            (end - start) / 1_000_000.0;

                    System.out.printf(
                            "Запуск %d: %.2f мс | Результат: %s%n",
                            i + 1,
                            times[i],
                            value
                    );
                }
            }
        }

        Arrays.sort(times);

        double median = times[1];

        System.out.printf(
                "Медианное время: %.2f мс%n",
                median
        );

        return median;
    }
}