package ru.kfu;

import org.apache.iceberg.DataFile;
import org.apache.iceberg.FileScanTask;
import org.apache.iceberg.ManifestFile;
import org.apache.iceberg.io.CloseableIterable;

import java.util.TreeMap;
import org.apache.iceberg.Table;
import org.apache.iceberg.Snapshot;
import org.apache.iceberg.catalog.Namespace;
import org.apache.iceberg.catalog.TableIdentifier;
import org.apache.iceberg.rest.RESTCatalog;

import java.util.HashMap;
import java.util.Map;
import java.io.IOException;
import java.time.Instant;
import java.sql.SQLException;
public class IcebergService {
    public void timeTravel(TrinoService trino)
            throws IOException, SQLException {

        try (RESTCatalog catalog = connect()) {

            Table table = catalog.loadTable(
                    TableIdentifier.of("shooter", "fact_events")
            );

            Snapshot current = table.currentSnapshot();

            if (current == null) {

                System.out.println("Таблица пустая");

                return;
            }

            Snapshot first = current;

            while (first.parentId() != null) {

                Snapshot parent = table.snapshot(
                        first.parentId()
                );

                if (parent == null) {
                    break;
                }

                first = parent;
            }

            System.out.println(
                    "\n===== РАННИЙ SNAPSHOT ====="
            );

            showSnapshotStats(table, first);

            System.out.println(
                    "\n===== ТЕКУЩИЙ SNAPSHOT ====="
            );

            showSnapshotStats(table, current);

            if (first.snapshotId() == current.snapshotId()) {

                System.out.println(
                        "Другие исторические версии недоступны"
                );

                return;
            }

            System.out.println(
                    "\n===== TIME TRAVEL ЧЕРЕЗ TRINO ====="
            );

            trino.query("""
                SELECT
                    'historical' AS version,
                    COUNT(*) AS total_rows
                FROM fact_events
                FOR VERSION AS OF %d

                UNION ALL

                SELECT
                    'current' AS version,
                    COUNT(*) AS total_rows
                FROM fact_events
                FOR VERSION AS OF %d
                """.formatted(
                    first.snapshotId(),
                    current.snapshotId()
            ));
        }
    }
    private void showSnapshotStats(
            Table table,
            Snapshot snapshot
    ) throws IOException {

        long files = 0;
        long rows = 0;
        long bytes = 0;

        try (CloseableIterable<FileScanTask> tasks =
                     table.newScan()
                             .useSnapshot(snapshot.snapshotId())
                             .planFiles()) {

            for (FileScanTask task : tasks) {

                DataFile file = task.file();

                files++;
                rows += file.recordCount();
                bytes += file.fileSizeInBytes();
            }
        }

        System.out.println("--------------------");

        System.out.println(
                "Snapshot ID: " + snapshot.snapshotId()
        );

        System.out.println(
                "Дата: " + Instant.ofEpochMilli(
                        snapshot.timestampMillis()
                )
        );

        System.out.println(
                "Операция: " + snapshot.operation()
        );

        System.out.println("Файлов: " + files);
        System.out.println("Записей в файлах: " + rows);

        System.out.printf(
                "Размер: %.3f ГБ%n",
                bytes / 1_000_000_000.0
        );
    }
    public void showManifests(String tableName)
            throws IOException {

        try (RESTCatalog catalog = connect()) {

            Table table = catalog.loadTable(
                    TableIdentifier.of("shooter", tableName)
            );

            Snapshot snapshot = table.currentSnapshot();

            if (snapshot == null) {
                System.out.println("Таблица пустая");
                return;
            }

            System.out.println("Таблица: " + tableName);

            System.out.println(
                    "Snapshot ID: " + snapshot.snapshotId()
            );

            int count = 0;

            for (ManifestFile manifest :
                    snapshot.allManifests(table.io())) {

                count++;

                System.out.println("--------------------");

                System.out.println(
                        "Путь: " + manifest.path()
                );

                System.out.println(
                        "Размер: " + manifest.length() + " байт"
                );

                System.out.println(
                        "Тип: " + manifest.content()
                );

                System.out.println(
                        "Добавлено файлов: "
                                + manifest.addedFilesCount()
                );

                System.out.println(
                        "Существующих файлов: "
                                + manifest.existingFilesCount()
                );

                System.out.println(
                        "Удалено файлов: "
                                + manifest.deletedFilesCount()
                );
            }

            System.out.println("Всего манифестов: " + count);
        }
    }
    public void showPartitions(String tableName)
            throws IOException {

        try (RESTCatalog catalog = connect()) {

            Table table = catalog.loadTable(
                    TableIdentifier.of("shooter", tableName)
            );

            Map<String, long[]> partitions = new TreeMap<>();

            try (CloseableIterable<FileScanTask> tasks =
                         table.newScan().planFiles()) {

                for (FileScanTask task : tasks) {

                    DataFile file = task.file();

                    String partition = task.spec()
                            .partitionToPath(file.partition());

                    if (partition.isEmpty()) {
                        partition = "Без партиционирования";
                    }

                    partition = task.spec().specId()
                            + ": " + partition;

                    long[] stats = partitions.computeIfAbsent(
                            partition,
                            key -> new long[3]
                    );

                    stats[0]++;
                    stats[1] += file.recordCount();
                    stats[2] += file.fileSizeInBytes();
                }
            }

            System.out.println("Таблица: " + tableName);

            System.out.printf(
                    "%-35s %10s %15s %12s%n",
                    "Партиция", "Файлы", "Записи", "Размер МБ"
            );

            for (Map.Entry<String, long[]> entry :
                    partitions.entrySet()) {

                long[] stats = entry.getValue();

                System.out.printf(
                        "%-35s %10d %15d %12.2f%n",
                        entry.getKey(),
                        stats[0],
                        stats[1],
                        stats[2] / 1_000_000.0
                );
            }

            System.out.println(
                    "Всего партиций: " + partitions.size()
            );
        }
    }
    public void showStorage() throws IOException {

        try (RESTCatalog catalog = connect()) {

            long totalFiles = 0;
            long totalRows = 0;
            long totalBytes = 0;

            System.out.printf(
                    "%-25s %12s %15s %12s%n",
                    "Таблица", "Файлы", "Записи", "Размер ГБ"
            );

            for (TableIdentifier identifier :
                    catalog.listTables(Namespace.of("shooter"))) {

                Table table = catalog.loadTable(identifier);

                long files = 0;
                long rows = 0;
                long bytes = 0;

                try (CloseableIterable<FileScanTask> tasks =
                             table.newScan().planFiles()) {

                    for (FileScanTask task : tasks) {

                        DataFile file = task.file();

                        files++;
                        rows += file.recordCount();
                        bytes += file.fileSizeInBytes();
                    }
                }

                System.out.printf(
                        "%-25s %12d %15d %12.3f%n",
                        identifier.name(),
                        files,
                        rows,
                        bytes / 1_000_000_000.0
                );

                totalFiles += files;
                totalRows += rows;
                totalBytes += bytes;
            }

            System.out.println("--------------------------------");

            System.out.println("Всего файлов: " + totalFiles);
            System.out.println("Всего записей: " + totalRows);

            System.out.printf(
                    "Общий размер: %.3f ГБ%n",
                    totalBytes / 1_000_000_000.0
            );
        }
    }
     RESTCatalog connect() {

        Map<String, String> properties = new HashMap<>();

        properties.put("uri", "http://localhost:8181");

        properties.put("warehouse", "s3://warehouse/");

        properties.put(
                "io-impl",
                "org.apache.iceberg.aws.s3.S3FileIO"
        );

        properties.put(
                "s3.endpoint",
                "http://localhost:9000"
        );

        properties.put("s3.path-style-access", "true");

        properties.put("s3.access-key-id", "lakeadmin");
        properties.put("s3.secret-access-key", "lakepassword");

        properties.put("client.region", "us-east-1");

        RESTCatalog catalog = new RESTCatalog();

        catalog.initialize("lake", properties);

        return catalog;
    }

    public void showTables() throws IOException {

        try (RESTCatalog catalog = connect()) {

            System.out.println("Таблицы Iceberg:");

            for (TableIdentifier identifier :
                    catalog.listTables(Namespace.of("shooter"))) {

                System.out.println(identifier);
            }
        }
    }

    public void showTableInfo(String tableName)
            throws IOException {

        try (RESTCatalog catalog = connect()) {

            Table table = catalog.loadTable(
                    TableIdentifier.of("shooter", tableName)
            );

            System.out.println("Таблица: " + table.name());

            System.out.println("Расположение: "
                    + table.location());

            System.out.println("\nСхема:");
            System.out.println(table.schema());

            System.out.println("\nПартиционирование:");
            System.out.println(table.spec());

            System.out.println("\nСвойства:");

            table.properties().forEach((key, value) ->
                    System.out.println(key + ": " + value)
            );

            Snapshot snapshot = table.currentSnapshot();

            if (snapshot != null) {

                System.out.println("\nТекущий snapshot: "
                        + snapshot.snapshotId());

                System.out.println("Manifest List: "
                        + snapshot.manifestListLocation());

                System.out.println("Статистика snapshot:");

                snapshot.summary().forEach((key, value) ->
                        System.out.println(key + ": " + value)
                );
            }
        }
    }

    public void showSnapshots(String tableName)
            throws IOException {

        try (RESTCatalog catalog = connect()) {

            Table table = catalog.loadTable(
                    TableIdentifier.of("shooter", tableName)
            );

            System.out.println("История snapshots:");

            for (Snapshot snapshot : table.snapshots()) {

                System.out.println("--------------------");

                System.out.println("ID: "
                        + snapshot.snapshotId());

                System.out.println("Parent ID: "
                        + snapshot.parentId());

                System.out.println("Operation: "
                        + snapshot.operation());

                System.out.println("Date: "
                        + Instant.ofEpochMilli(
                        snapshot.timestampMillis()
                ));

                System.out.println("Manifest List: "
                        + snapshot.manifestListLocation());
            }
        }
    }
}