package ru.kfu;

import org.apache.iceberg.Table;
import org.apache.iceberg.DataFile;
import org.apache.iceberg.FileScanTask;
import org.apache.iceberg.FileFormat;
import org.apache.iceberg.catalog.TableIdentifier;
import org.apache.iceberg.rest.RESTCatalog;
import org.apache.iceberg.io.CloseableIterable;
import org.apache.iceberg.io.InputFile;
import org.apache.iceberg.io.SeekableInputStream;

import org.apache.parquet.format.FileMetaData;
import org.apache.parquet.format.RowGroup;
import org.apache.parquet.format.ColumnChunk;
import org.apache.parquet.format.ColumnMetaData;
import org.apache.parquet.format.SchemaElement;
import org.apache.parquet.format.Util;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public class ParquetService {

    private final IcebergService iceberg;

    public ParquetService(IcebergService iceberg) {
        this.iceberg = iceberg;
    }

    public void inspectFile(String tableName)
            throws IOException {

        try (RESTCatalog catalog = iceberg.connect()) {

            Table table = catalog.loadTable(
                    TableIdentifier.of("shooter", tableName)
            );

            try (CloseableIterable<FileScanTask> tasks =
                         table.newScan().planFiles()) {

                for (FileScanTask task : tasks) {

                    DataFile file = task.file();

                    if (file.format() != FileFormat.PARQUET) {
                        continue;
                    }

                    InputFile input = table.io()
                            .newInputFile(file.path().toString());

                    System.out.println("Таблица: " + tableName);
                    System.out.println("Файл: " + file.path());

                    System.out.printf(
                            "Размер файла: %.3f МБ%n",
                            input.getLength() / 1_000_000.0
                    );

                    FileMetaData metadata = readFooter(input);

                    showMetadata(metadata);

                    return;
                }

                System.out.println("Parquet-файлы не найдены");
            }
        }
    }

    private FileMetaData readFooter(InputFile file)
            throws IOException {

        long length = file.getLength();

        if (length < 12) {
            throw new IOException("Некорректный Parquet-файл");
        }

        try (SeekableInputStream stream = file.newStream()) {

            stream.seek(length - 8);

            byte[] tail = stream.readNBytes(8);

            if (tail.length != 8) {
                throw new IOException("Не удалось прочитать конец файла");
            }

            ByteBuffer buffer = ByteBuffer.wrap(tail)
                    .order(ByteOrder.LITTLE_ENDIAN);

            int footerLength = buffer.getInt();

            String magic = new String(
                    tail, 4, 4, StandardCharsets.US_ASCII
            );

            if (!magic.equals("PAR1")) {
                throw new IOException("Нет сигнатуры PAR1");
            }

            if (footerLength <= 0 || footerLength > length - 12) {
                throw new IOException("Некорректный размер Footer");
            }

            System.out.println(
                    "Размер Footer: " + footerLength + " байт"
            );

            stream.seek(length - 8 - footerLength);

            byte[] footer = stream.readNBytes(footerLength);

            if (footer.length != footerLength) {
                throw new IOException("Footer прочитан не полностью");
            }

            return Util.readFileMetaData(
                    new ByteArrayInputStream(footer)
            );
        }
    }

    private void showMetadata(FileMetaData metadata) {

        System.out.println("\n===== FOOTER =====");

        System.out.println(
                "Версия метаданных: " + metadata.getVersion()
        );

        System.out.println(
                "Создано: " + metadata.getCreated_by()
        );

        System.out.println(
                "Количество строк: " + metadata.getNum_rows()
        );

        System.out.println(
                "Количество Row Groups: "
                        + metadata.getRow_groupsSize()
        );

        System.out.println("\n===== СХЕМА =====");

        for (SchemaElement element : metadata.getSchema()) {

            System.out.println(
                    element.getName()
                            + " | Тип: " + element.getType()
            );
        }

        long totalCompressed = 0;
        long totalUncompressed = 0;

        int groupNumber = 0;

        for (RowGroup group : metadata.getRow_groups()) {

            groupNumber++;

            System.out.println(
                    "\n===== ROW GROUP " + groupNumber + " ====="
            );

            System.out.println(
                    "Строк: " + group.getNum_rows()
            );

            for (ColumnChunk column : group.getColumns()) {

                if (!column.isSetMeta_data()) {
                    continue;
                }

                ColumnMetaData data = column.getMeta_data();

                System.out.println("--------------------");

                System.out.println(
                        "Колонка: " + data.getPath_in_schema()
                );

                System.out.println(
                        "Тип: " + data.getType()
                );

                System.out.println(
                        "Сжатие: " + data.getCodec()
                );

                System.out.println(
                        "Кодирование: " + data.getEncodings()
                );

                System.out.println(
                        "Значений: " + data.getNum_values()
                );

                System.out.println(
                        "Размер до сжатия: "
                                + data.getTotal_uncompressed_size()
                );

                System.out.println(
                        "Размер после сжатия: "
                                + data.getTotal_compressed_size()
                );

                if (data.isSetStatistics()) {

                    System.out.println(
                            "Статистика: " + data.getStatistics()
                    );
                }

                totalCompressed +=
                        data.getTotal_compressed_size();

                totalUncompressed +=
                        data.getTotal_uncompressed_size();
            }
        }

        System.out.println("\n===== ИТОГИ =====");

        System.out.printf(
                "До сжатия: %.3f МБ%n",
                totalUncompressed / 1_000_000.0
        );

        System.out.printf(
                "После сжатия: %.3f МБ%n",
                totalCompressed / 1_000_000.0
        );

        if (totalCompressed > 0) {

            System.out.printf(
                    "Коэффициент сжатия: %.2fx%n",
                    (double) totalUncompressed / totalCompressed
            );
        }

        if (totalUncompressed > 0) {

            System.out.printf(
                    "Экономия места: %.2f%%%n",
                    100.0 * (1.0 -
                            (double) totalCompressed
                                    / totalUncompressed)
            );
        }
    }
}