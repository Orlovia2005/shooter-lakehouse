package ru.kfu;

public class Main {

    public static void main(String[] args) throws Exception {

        // Подключение к Trino
        TrinoService trino = new TrinoService();

        // Автоматический запуск из Docker после заполнения исходных таблиц.
        // Без аргументов сохраняется прежний ручной режим.
        if (args.length == 1 && "--bootstrap".equals(args[0])) {
            AggregationService aggregation = new AggregationService(trino);
            aggregation.buildUserDaily();
            aggregation.buildMetricsDaily();

            MetricsService metrics = new MetricsService(trino);
            metrics.exportAll();

            ValidationService validation = new ValidationService(trino);
            validation.validate();
            System.out.println("Аналитика готова.");
            return;
        }


        // ==================================================
        // 1. ПРОВЕРКА ПОДКЛЮЧЕНИЯ И ТАБЛИЦ
        // ==================================================

        // Проверка подключения к Trino
        // trino.query("SELECT 1");

        // Вывод всех восьми таблиц
        // trino.query("SHOW TABLES FROM lake.shooter");

        // Просмотр структуры основной витрины
        // trino.query("DESCRIBE agg_user_daily");

        // Просмотр структуры витрины дневных метрик
        // trino.query("DESCRIBE agg_metrics_daily");

        // Просмотр данных пользователей
        // trino.query("SELECT * FROM dim_users LIMIT 10");

        // Просмотр основной витрины
        // trino.query("SELECT * FROM agg_user_daily LIMIT 10");

        // Просмотр дневных метрик
        // trino.query("SELECT * FROM agg_metrics_daily ORDER BY dt DESC LIMIT 10");


        // ==================================================
        // 2. ПОСТРОЕНИЕ АНАЛИТИЧЕСКИХ ВИТРИН
        // ==================================================

        AggregationService aggregation =
                new AggregationService(trino);

        // Построение основной витрины agg_user_daily.
        // Одна строка — один игрок за активный день.
        // Сессии, игровое время, матчи, убийства,
        // смерти, победы и выручка.
        // aggregation.buildUserDaily();

        // Построение витрины agg_metrics_daily.
        // Одна строка — продуктовые метрики за день.
        // Запускается после построения agg_user_daily.
        // aggregation.buildMetricsDaily();


        // ==================================================
        // 3. РАСЧЕТ ПРОДУКТОВЫХ МЕТРИК
        // ==================================================

        MetricsService metrics = new MetricsService(trino);

        // Аудитория:
        // DAU, WAU, MAU, Stickiness, New Users.
        // Результат: audience.csv
        // metrics.audience();

        // Удержание:
        // Classic Retention, Rolling Retention, Churn.
        // Результат: retention.csv
        // metrics.retention();

        // Вовлеченность:
        // Sessions per DAU, Avg Session Length,
        // Playtime per DAU, Matches per DAU.
        // Результат: engagement.csv
        // metrics.engagement();

        // Распределение игроков по времени в игре.
        // Результат: playtime_distribution.csv
        // metrics.playtimeDistribution();

        // Дневная монетизация:
        // Revenue, Paying Share, ARPDAU, ARPPU.
        // Результат: monetization.csv
        // metrics.monetization();

        // Когортная монетизация:
        // LTV, Conversion, ARPPU по дням жизни.
        // Результат: cohort_monetization.csv
        // metrics.cohortMonetization();

        // Расчет и экспорт ВСЕХ метрик.
        // Создает все семь CSV-файлов в папке results.
        // При запуске этого метода отдельно вызывать
        // предыдущие методы не нужно.
        // metrics.exportAll();


        // ==================================================
        // 4. ПРОВЕРКА КОРРЕКТНОСТИ ДАННЫХ
        // ==================================================

        ValidationService validation =
                new ValidationService(trino);

        // Проверка данных и аналитических витрин
        validation.validate();


        // ==================================================
        // ДОПОЛНИТЕЛЬНЫЕ ЭКСПЕРИМЕНТЫ
        // Не входят в обязательную часть итогового ТЗ.
        // ==================================================


        // ==================================================
        // 5. APACHE ICEBERG
        // ==================================================

        // IcebergService iceberg = new IcebergService();

        // Вывод списка таблиц Iceberg
        // iceberg.showTables();

        // Информация о структуре таблицы
        // iceberg.showTableInfo("fact_events");

        // Просмотр истории снимков таблицы (snapshots)
        // iceberg.showSnapshots("fact_events");

        // Размер таблиц, количество файлов и записей
        // iceberg.showStorage();

        // Просмотр манифестов таблицы
        // iceberg.showManifests("fact_events");

        // Просмотр партиций таблицы
        // iceberg.showPartitions("fact_events");


        // ==================================================
        // 6. APACHE PARQUET
        // ==================================================

        // ParquetService parquet = new ParquetService(iceberg);

        // Исследование внутренней структуры Parquet-файла,
        // метаданных, групп строк и столбцов.
        // parquet.inspectFile("fact_events");


        // ==================================================
        // 7. TIME TRAVEL
        // ==================================================

        // Получение исторических данных таблицы Iceberg
        // с использованием предыдущего snapshot.
        // iceberg.timeTravel(trino);


        // ==================================================
        // 8. BENCHMARK
        // ==================================================

        // BenchmarkService benchmark =
        //         new BenchmarkService(trino);

        // Эксперименты по измерению скорости SQL-запросов
        // benchmark.runAll();


        // ==================================================
        // 9. ОПТИМИЗАЦИЯ ICEBERG
        // ==================================================

        // OptimizationService optimization =
        //         new OptimizationService(trino);

        // Эксперимент по объединению файлов (Compaction)
        // и сравнению состояния до и после оптимизации.
        // optimization.runExperiment();

        // Оптимизация манифестов Iceberg
        // optimization.optimizeManifests();


        // ==================================================
        // ЗАВЕРШЕНИЕ ПРОГРАММЫ
        // ==================================================

        System.out.println("Работа программы завершена.");
    }
}