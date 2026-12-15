# Shooter Lakehouse — КФУ

Учебный проект по расчёту продуктовых метрик онлайн-шутера.

## Запуск с нуля одной командой

Нужен Docker Desktop (Linux containers / WSL2 на Windows) с Docker Compose v2. Java, Maven и Python на хосте устанавливать не требуется: они находятся в контейнерах. Для первого запуска нужен интернет. Рекомендуется 16 ГБ RAM на ПК (8–10 ГБ для Docker), 4+ CPU и 30–40 ГБ свободного места для Docker.

Скачайте репозиторий или распакуйте архив, откройте терминал в его корне:

```powershell
git clone https://github.com/Orlovia2005/shooter-lakehouse.git
cd shooter-lakehouse
docker compose up -d --build
```

Compose автоматически выполняет следующие шаги:

1. Запускает S3, Iceberg REST, Trino и Prometheus, создаёт bucket warehouse.
2. Контейнер generator создаёт восемь таблиц и генерирует полный набор исходных данных: 100 000 пользователей, 90 дней с 2026-08-01, seed 42, целевой объём 10 GB (десятичные GB).
3. Контейнер analytics запускает Java с аргументом --bootstrap: строит agg_user_daily и agg_metrics_daily, экспортирует семь CSV-файлов и выполняет проверки.
4. После успешного завершения обоих одноразовых контейнеров запускается Grafana с пятью готовыми дашбордами.

Первый запуск требует времени на скачивание образов, генерацию 10 ГБ и расчёты. Данные не скачиваются с GitHub: они воспроизводятся локально. В другом терминале можно следить за прогрессом:

```powershell
docker compose logs -f generator analytics
docker compose ps -a
```

generator и analytics должны завершиться с кодом 0. Grafana должна иметь статус Up. Ctrl+C при просмотре логов не останавливает контейнеры.

Откройте **http://127.0.0.1:3000/dashboards** (логин admin, пароль lakegrafana). Дашборды используют исторический диапазон 01.08–29.10.2026, а не текущие календарные даты.

## Что реализовано

- Docker Compose: S3-совместимое хранилище, Iceberg REST Catalog 1.6.0, Trino 477, Prometheus и Grafana 11.6.0.
- DDL восьми Iceberg-таблиц: `sql/01_create_tables.sql`. Файлы Parquet, сжатие ZSTD.
- Python-генератор связных синтетических данных: `generator/main.py`, `generator/model.py`. Запись через Iceberg REST/S3, без миллионов SQL INSERT.
- Java 21/JDBC: `AggregationService.java` строит две витрины; `MetricsService.java` выполняет расчёты и экспорт; `ValidationService.java` проверяет данные; `TrinoService.java` выполняет SQL.
- Семь CSV с результатами в `analytics-java/shooter-analytics/results/`.
- Пять дашбордов: Overview, Audience, Retention, Engagement, Monetization (31 панель). JSON и автоматическая загрузка в `grafana/`.

## Таблицы

| Таблица | Логический ключ | Назначение |
|---|---|---|
| dim_users | user_id | Справочник игроков |
| fact_sessions | session_id | Игровые сессии |
| fact_events | event_id | События клиента/сервера |
| fact_matches | match_id | Матчи |
| fact_match_players | match_id, user_id | Результаты игроков в матчах |
| fact_payments | payment_id | Платежи и возвраты |
| agg_user_daily | dt, user_id | Витрина игрока за активный день |
| agg_metrics_daily | dt | Дневная витрина метрик |

В ТЗ описано семь таблиц, но требуется DDL восьми; восьмая таблица — agg_metrics_daily. Iceberg не накладывает обычные PK/FK ограничения: связи формируются генератором и проверяются SQL.

Основная витрина формируется из сессий, матчей и платежей по паре dt/user_id; боты и тестовые аккаунты исключены. Метрики включают DAU, WAU, MAU, Stickiness, New Users, Classic/Rolling Retention, Churn, вовлечённость, Revenue, Paying Share, ARPDAU, ARPPU, LTV и Conversion. Расчёты SQL выполняет Trino. Grafana читает витрины и выполняет дополнительные запросы непосредственно в Trino, не из CSV.

## Повторный запуск и остановка

```powershell
docker compose down
docker compose up -d --build
```

Обычный down сохраняет именованные тома. При повторном запуске generator использует уже подготовленный полный набор, если находит исходные таблицы и заполненные витрины ожидаемого периода; иначе возобновляет генерацию с прежними параметрами. Несовместимые исходные данные не удаляются автоматически. Analytics повторно строит только две производные витрины и обновляет CSV; исходные таблицы не очищаются.

Не выполняйте `docker compose down -v` для обычной остановки: команда удаляет локальное хранилище и каталог Iceberg. Не запускайте несколько генераторов одновременно. При прерванном первом запуске используйте ту же команду up; генератор сохраняет завершённые пакеты в snapshots.

## Проверка и диагностика

```powershell
docker compose ps -a
docker compose run --rm --no-deps generator status
docker compose exec trino trino --execute "SHOW TABLES FROM lake.shooter"
docker compose exec trino trino --execute "SELECT * FROM lake.shooter.agg_metrics_daily ORDER BY dt DESC LIMIT 5"
docker compose logs --tail 100 generator analytics grafana
```

Для ручной работы после запуска доступны CLI generator init, generate, status, test. Дополнительные SQL-проверки — sql/02_smoke_checks.sql. Ручной режим Java (Main без аргументов) выполняет валидацию. Для повторного расчёта после завершения генерации:

```powershell
docker compose run --rm --no-deps analytics --bootstrap
```

| Сервис | URL |
|---|---|
| Grafana | http://127.0.0.1:3000 |
| Trino | http://127.0.0.1:8080 |
| MinIO Console | http://127.0.0.1:9001 |
| Iceberg REST | http://127.0.0.1:8181/v1/config |
| Prometheus | http://127.0.0.1:9090/targets |

Учебные пароли указаны в .env.example и docker-compose.yml; порты привязаны к 127.0.0.1. Для изменения параметров скопируйте .env.example в .env до первого запуска. Эти настройки не предназначены для production.

Данные первоначального проекта генерировались и анализировались локально; новый полностью автоматический сценарий Compose требует проверки на чистом окружении.
