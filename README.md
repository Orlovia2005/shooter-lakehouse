# Shooter Lakehouse — КФУ

Учебный проект по расчёту продуктовых метрик онлайн-шутера.

## Запуск готового проекта (без генерации)

Для запуска с уже заполненной базой нужен архив **shooter-lakehouse-ready.zip**, переданный вместе со ссылкой на репозиторий. Сам GitHub хранит исходный код и CSV, но не многогигабайтную базу.

1. Установите Docker Desktop с Docker Compose v2 (Linux containers).
2. Полностью распакуйте архив на диск. Внутри папки shooter-lakehouse должен находиться файл snapshot-backup/database.tar.gz.
3. Откройте терминал в папке shooter-lakehouse и выполните:

```powershell
docker compose up -d --build
```

Контейнер snapshot восстанавливает исходные Docker volumes minio-data и catalog-data из локального архива, затем запускаются MinIO, Iceberg REST, Trino, Prometheus и Grafana. **Генерация данных, создание таблиц и повторный расчёт метрик при обычном запуске не выполняются.** В снимок входят обе заполненные витрины и все исходные таблицы. CSV и настройки пяти дашбордов входят в ZIP отдельно.

На первом запуске требуется распаковка базы и, если образов ещё нет, их скачивание/сборка. Рекомендуется 16 ГБ RAM на ПК, 8–10 ГБ для Docker и достаточное свободное место для ZIP, распакованной копии, восстановленных томов и образов (ориентир 40–50 ГБ). Данные не передаются сторонним сервисам во время восстановления.

```powershell
docker compose ps -a
docker compose logs --tail 100 snapshot
```

snapshot должен завершиться с кодом 0, остальные основные сервисы — запуститься. Откройте **http://127.0.0.1:3000/dashboards** (admin / lakegrafana). Исторический период графиков: 01.08–29.10.2026.

## Создание архива на компьютере автора

В рабочем репозитории с уже заполненными исходными и агрегированными таблицами:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\make-delivery.ps1
```

Скрипт остановит контейнеры для согласованной копии, прочитает существующие тома только для чтения и создаст один ZIP64-архив shooter-lakehouse-ready.zip рядом с папкой проекта. В архив входят отслеживаемые Git файлы текущего HEAD, а также точный снимок S3 и каталога Iceberg. Незакоммиченные изменения, .git и локальный .env не включаются. Используются стандартные учебные настройки окружения. Перед передачей снимка убедитесь, что он содержит только предназначенные для сдачи синтетические данные.

Скрипт не удаляет базу и не запускает генератор. Для возобновления работы автора:

```powershell
docker compose up -d
```

## Повторный запуск

Обычный docker compose down сохраняет именованные тома. При следующем запуске snapshot обнаруживает существующий каталог и warehouse и не распаковывает данные заново. При несовместимых непустых томах или прерванном восстановлении скрипт останавливается, а не перезаписывает данные. Для новой чистой установки можно использовать другое имя проекта, например docker compose -p shooter-review up -d --build (при отсутствии конфликтов портов). Не удаляйте тома существующего проекта; команда docker compose down -v уничтожает локальные данные.

## Что реализовано

- Окружение Docker Compose: S3-совместимое хранилище, Iceberg REST Catalog, Trino 477, Prometheus, Grafana 11.6.0.
- DDL восьми таблиц в sql/01_create_tables.sql. Файлы Parquet, сжатие ZSTD.
- Python-генератор связанных синтетических данных: generator/main.py, generator/model.py.
- Java 21/JDBC: AggregationService.java строит две витрины; MetricsService.java рассчитывает показатели и экспортирует CSV; ValidationService.java проверяет данные; TrinoService.java выполняет SQL.
- Семь CSV в analytics-java/shooter-analytics/results.
- Пять дашбордов Grafana: Overview, Audience, Retention, Engagement, Monetization (31 панель).

| Таблица | Логический ключ | Назначение |
|---|---|---|
| dim_users | user_id | Справочник игроков |
| fact_sessions | session_id | Сессии |
| fact_events | event_id | События |
| fact_matches | match_id | Матчи |
| fact_match_players | match_id, user_id | Участники матчей |
| fact_payments | payment_id | Платежи и возвраты |
| agg_user_daily | dt, user_id | Витрина игрока за день |
| agg_metrics_daily | dt | Дневная витрина метрик |

В ТЗ описано семь таблиц и требуется DDL восьми. Восьмая таблица — agg_metrics_daily. Метрики: DAU, WAU, MAU, Stickiness, New Users, Classic/Rolling Retention, Churn, вовлечённость, Revenue, Paying Share, ARPDAU, ARPPU, LTV, Conversion. SQL выполняет Trino. Grafana получает данные непосредственно из Trino, а не из CSV.

## Ручной запуск инструментов (не нужен для готового снимка)

Генератор и Java-аналитика отключены по умолчанию через профиль tools. Команды ниже предназначены только для разработки и отдельного окружения; не запускайте генерацию на готовой базе.

```powershell
docker compose run --rm --no-deps generator status
docker compose exec trino trino --execute "SHOW TABLES FROM lake.shooter"
docker compose exec trino trino --execute "SELECT * FROM lake.shooter.agg_metrics_daily ORDER BY dt DESC LIMIT 5"
```

При необходимости вручную пересчитать витрины и выгрузить CSV в уже запущенном окружении:

```powershell
docker compose run --rm --no-deps --build analytics --bootstrap
```

SQL-проверки находятся в sql/02_smoke_checks.sql, исходники генератора и его тестов сохранены. Учебные пароли — в .env.example и docker-compose.yml. Порты привязаны к 127.0.0.1.

| Сервис | URL |
|---|---|
| Grafana | http://127.0.0.1:3000 |
| Trino | http://127.0.0.1:8080 |
| MinIO | http://127.0.0.1:9001 |
| Iceberg REST | http://127.0.0.1:8181/v1/config |
| Prometheus | http://127.0.0.1:9090/targets |

Сценарий упаковки и восстановления должен быть проверен на отдельной чистой установке перед сдачей. Исходная база сохраняется без изменений.
