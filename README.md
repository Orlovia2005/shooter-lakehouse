# Shooter Lakehouse — КФУ

Первый этап учебного проекта по расчету продуктовых метрик онлайн-шутера.
Основа: предоставленный `docker-compose.yml` (оригинал сохранен в `docker-compose.original.yml`) и схема `KFU_Metrics_Specification.pdf`.

## Что входит

- MinIO (S3-совместимое хранилище), Iceberg REST Catalog 1.6.0 с постоянной SQLite БД, Trino 477, Prometheus, Grafana.
- SQL DDL восьми Iceberg v2 таблиц в каталоге `lake`, схеме `shooter`. Формат файлов Parquet, сжатие ZSTD.
- Генератор связных данных на Python, NumPy, PyArrow и PyIceberg. Trino используется для DDL и проверки; массовая запись идет прямо через Iceberg REST Catalog и S3 API, без миллионов SQL INSERT.
- Малый режим, полный режим с целевым объемом 10 GB, возобновление по зафиксированным снимкам Iceberg, проверка количества записей и объема, 7 тестов модели.

В этом этапе витрины `agg_user_daily` и `agg_metrics_daily` созданы, но остаются пустыми. Их расчет, продуктовые SQL-метрики и дашборды — следующие этапы. Grafana уже имеет конфигурацию источников данных; Prometheus настроен на Trino и MinIO. Технический мониторинг контейнеров CPU/RAM отдельно не настроен.

## 1. Требования

- Docker Desktop (на Windows — Linux containers / WSL2), Docker Compose v2.
- Интернет для первого скачивания образов и Python-библиотек.
- Рекомендуется 16 GB RAM на ПК (Docker выделить около 8–10 GB), 4+ логических CPU и 30–40 GB свободного пространства на диске Docker. Объем может быть больше из-за метаданных и незавершенных записей.
- AWS-аккаунт не требуется. Внешние сервисы не используются при генерации.
- Python на основной ОС не нужен: генератор работает внутри контейнера.

Порты привязаны к 127.0.0.1; учебные пароли не предназначены для production. Если порты заняты, измените только их внешнюю часть в compose. При изменении учетных данных скопируйте `.env.example` в `.env` и отредактируйте его **до первого запуска**.

## 2. Запуск окружения

Откройте PowerShell/Terminal в распакованной папке `shooter-lakehouse`.

```powershell
docker compose config
docker compose up -d --build
docker compose ps -a
```

`minio-init` должен завершиться с кодом 0: он создает bucket `warehouse`. REST Catalog и Trino должны быть запущены. При первом запуске Grafana также скачивает плагин Trino.

```powershell
docker compose run --rm --build generator init
```

Команда ожидает готовности Trino и каталога, затем создает восемь таблиц. Повторное выполнение DDL безопасно.

```powershell
docker compose exec trino trino --execute "SHOW TABLES FROM lake.shooter"
```

## 3. Быстрая проверка (рекомендуется)

```powershell
docker compose run --rm generator test
docker compose run --rm generator demo
docker compose run --rm generator status
```

Demo: 1000 игроков, 14 дней, около 25 MB сжатых файлов. По завершении выведется таблица с числом строк и размером. В MinIO должны появиться файлы `data/*.parquet` и `metadata/` в `warehouse/shooter/`.

**Важно:** demo и полный набор используют одни и те же таблицы. Перед переходом к полной генерации удалите только восемь учебных таблиц (команда необратима для этих данных):

```powershell
docker compose run --rm generator reset --yes
```

## 4. Полная генерация 10 GB

```powershell
docker compose run --rm generator generate
```

Команда сама создаст недостающие таблицы. По умолчанию: 100 000 зарегистрированных игроков, 90 календарных дней с 2026-08-01, seed 42, пакеты не больше 250 000 событий. Генератор сначала записывает пользователей, сессии, матчи, участников матчей, платежи; затем генерирует телеметрию, пропорционально распределяя объем по дням активности. Количество событий динамическое (обычно десятки или сотни миллионов, зависит от компрессии).

Цель — **10 000 000 000 байт** суммарно в актуальных Parquet data files шести исходных таблиц, а не размер несжатых данных, образов Docker, манифестов или снимков. После каждого пакета учитывается фактический размер файлов из summary Iceberg. Возможен небольшой выход за целевой размер из-за округления пакетов. Для 10 GiB вместо десятичных GB задайте `--target-gb 10.73741824`.

Если ресурсов мало, уменьшите размер пакета (это увеличит число файлов/коммитов):

```powershell
docker compose run --rm generator generate --event-batch 100000
```

Другой пример (пустые таблицы обязательны):

```powershell
docker compose run --rm generator generate --target-gb 1 --users 20000 --days 45
```

Если генерация прервалась, повторите **тот же набор параметров** с `--resume`:

```powershell
docker compose run --rm generator generate --resume
```

Для нестандартных параметров повторите и их. Маркеры batch/run сохраняются атомарно со snapshot, уже зафиксированные пакеты пропускаются. Незакоммиченные файлы после сбоя могут остаться в S3 как orphan files; не удаляйте их вручную во время записи. Не запускайте два генератора одновременно и не изменяйте исходные таблицы до завершения генерации. Для другой конфигурации требуется reset.

## 5. Таблицы

| Таблица | Логический ключ | Партиционирование |
|---|---|---|
| dim_users | user_id | без партиций |
| fact_sessions | session_id | day(started_at) |
| fact_events | event_id | day(event_ts) |
| fact_matches | match_id | day(started_at) |
| fact_match_players | match_id, user_id | day(match_started_at) |
| fact_payments | payment_id | month(paid_at) |
| agg_user_daily | dt, user_id | month(dt) |
| agg_metrics_daily | dt | без партиций |

Первые семь таблиц и их поля взяты из исходного ТЗ, SQL-типы адаптированы для Trino: STRING → VARCHAR, INT → INTEGER, MAP<STRING,STRING> → MAP(VARCHAR,VARCHAR). TIMESTAMP(6) используется как время UTC без зоны. Восьмая таблица — дополнительная дневная витрина, поскольку в ТЗ требуется восемь таблиц, а описано семь. Iceberg не обеспечивает обычные PK/FK ограничения: генератор создает согласованные связи, проверка делается SQL и тестами.

События содержат измерения клиента (latency, FPS, координаты, client tick, trace ID, слот сервера) и параметры событий tutorial/shop. Это синтетическая игровая телеметрия, а не бессмысленный текст для увеличения файла. Сессии начинаются после регистрации; матчи проходят в пределах сессий, матчи содержат 10 игроков; платежи и возвраты связаны с игроками. Создаются боты, тестовые аккаунты и часть незакрытых сессий на последнюю дату.

## 6. Проверка и интерфейсы

```powershell
docker compose run --rm generator status
docker compose exec trino trino --execute "SELECT * FROM lake.shooter.dim_users LIMIT 5"
docker compose exec trino trino --execute 'SELECT count(*) FROM lake.shooter.fact_sessions'
```

Дополнительные SQL проверки находятся в `sql/02_smoke_checks.sql`; их можно выполнить в Trino CLI или любом SQL-клиенте. Для оценки объема используется `$files`, без полного сканирования телеметрии. Число строк по метаданным соответствует генерации append-only (после будущих row-level deletes для числа живых строк надо использовать COUNT(*)).

| Сервис | URL | Учетные данные по умолчанию |
|---|---|---|
| MinIO Console | http://localhost:9001 | lakeadmin / lakepassword |
| Trino UI | http://localhost:8080 | любое имя, без пароля |
| Iceberg REST | http://localhost:8181/v1/config | нет |
| Prometheus | http://localhost:9090/targets | нет |
| Grafana | http://localhost:3000 | admin / lakegrafana |

Grafana → Connections → Data sources: проверьте Prometheus и Trino (URL внутри сети `http://trino:8080`). Если автоматическая установка плагина не сработала, установите Trino datasource из каталога плагинов и перезапустите Grafana.

## 7. Остановка и диагностика

```powershell
docker compose down
docker compose logs --tail=100 iceberg-rest trino minio grafana
```

Обычный `down` оставляет данные в именованных volumes. Не используйте `docker compose down -v`, если хотите сохранить базу: эта команда полностью уничтожает локальные тома, включая все данные проекта и каталог.

Если `init` не проходит, проверьте `docker compose ps -a` и логи MinIO, minio-init, iceberg-rest и Trino. Если графики отсутствуют, проверьте статус targets в Prometheus и установку плагина Grafana. Если заполнение 10 GB слишком медленное, используйте сначала demo, проверьте свободное место и работу Docker.

## 8. Проверка при подготовке

Синтаксис Python компилировался, YAML успешно разобран, 7 модульных тестов генератора прошли. Docker и требуемые Python-клиенты отсутствовали в среде подготовки, поэтому интеграционный запуск контейнеров, реальная запись Parquet и достижение 10 GB должны быть подтверждены запуском demo и полной генерации на вашем компьютере. Версии большей части компонентов зафиксированы; minio/mc остался на latest как в исходном compose.

Справочные материалы: https://trinodb.github.io/docs.trino.io/477/connector/iceberg.html ; https://trinodb.github.io/docs.trino.io/477/object-storage.html ; https://py.iceberg.apache.org/api/ ; https://grafana.com/grafana/plugins/trino-datasource/ .
