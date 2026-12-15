package ru.kfu;

import java.sql.SQLException;

public class OptimizationService {

    private final TrinoService trino;
    private final BenchmarkService benchmark;

    public OptimizationService(TrinoService trino) {

        this.trino = trino;
        this.benchmark = new BenchmarkService(trino);
    }

    public void showStatistics() throws SQLException {

        trino.query("""
                SELECT
                    COUNT(*) AS files,

                    SUM(record_count) AS total_rows,

                    ROUND(
                        SUM(file_size_in_bytes)
                        / 1000000000.0, 3
                    ) AS size_gb,

                    ROUND(
                        AVG(file_size_in_bytes)
                        / 1000000.0, 2
                    ) AS avg_file_mb

                FROM "fact_events$files"

                WHERE content = 0
                """);
    }
    public void optimizeManifests() throws SQLException {

        System.out.println("\n===== МАНИФЕСТЫ ДО =====");

        trino.query("""
            SELECT COUNT(*) AS manifests
            FROM "fact_events$manifests"
            """);

        trino.execute("""
            ALTER TABLE fact_events
            EXECUTE optimize_manifests
            """);

        System.out.println("\n===== МАНИФЕСТЫ ПОСЛЕ =====");

        trino.query("""
            SELECT COUNT(*) AS manifests
            FROM "fact_events$manifests"
            """);
    }
    public void optimize() throws SQLException {

        System.out.println("\n===== COMPACTION =====");

        long start = System.nanoTime();

        trino.execute("""
            ALTER TABLE fact_events
            EXECUTE optimize(
                file_size_threshold => '128MB'
            )

            WHERE CAST(event_ts AS DATE)
                = DATE '2026-10-29'
            """);

        long end = System.nanoTime();

        System.out.printf(
                "Оптимизация завершена за %.2f сек.%n",
                (end - start) / 1_000_000_000.0
        );
    }
    public void runExperiment() throws SQLException {

        String sql = """
            SELECT SUM(length(event_name))
            FROM fact_events

            WHERE event_ts >=
                TIMESTAMP '2026-10-29 00:00:00'

            AND event_ts <
                TIMESTAMP '2026-10-30 00:00:00'
            """;

        System.out.println("\n===== ДО ОПТИМИЗАЦИИ =====");

        showStatistics();
        showDayStatistics();

        double before = benchmark.benchmark(
                "До оптимизации",
                sql
        );

        optimize();

        System.out.println("\n===== ПОСЛЕ ОПТИМИЗАЦИИ =====");

        showStatistics();
        showDayStatistics();

        double after = benchmark.benchmark(
                "После оптимизации",
                sql
        );

        System.out.println("\n===== РЕЗУЛЬТАТ =====");

        System.out.printf(
                "До: %.2f мс%n", before
        );

        System.out.printf(
                "После: %.2f мс%n", after
        );

        System.out.printf(
                "Отношение времени: %.2fx%n",
                before / after
        );

        System.out.printf(
                "Изменение времени: %.2f%%%n",
                100.0 * (before - after) / before
        );
    }
    public void showDayStatistics() throws SQLException {

        trino.query("""
                SELECT
                    COUNT(*) AS total_rows,

                    COUNT(DISTINCT "$path") AS files,

                    TO_HEX(CHECKSUM(event_id)) AS checksum

                FROM fact_events

                WHERE event_ts >=
                    TIMESTAMP '2026-10-29 00:00:00'

                AND event_ts <
                    TIMESTAMP '2026-10-30 00:00:00'
                """);
    }
}