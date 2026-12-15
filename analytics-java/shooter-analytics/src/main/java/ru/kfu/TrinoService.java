package ru.kfu;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;

public class TrinoService {

    private final String url =
            "jdbc:trino://" + System.getenv().getOrDefault("TRINO_HOST", "localhost")
                    + ":" + System.getenv().getOrDefault("TRINO_PORT", "8080")
                    + "/lake/shooter";

    public Connection connect() throws SQLException {
        return DriverManager.getConnection(url, "admin", null);
    }

    public void query(String sql) throws SQLException {

        try (
                Connection connection = connect();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)
        ) {

            ResultSetMetaData metadata = result.getMetaData();
            int columns = metadata.getColumnCount();

            for (int i = 1; i <= columns; i++) {
                System.out.print(metadata.getColumnName(i) + "\t");
            }

            System.out.println();

            while (result.next()) {
                for (int i = 1; i <= columns; i++) {
                    System.out.print(result.getString(i) + "\t");
                }

                System.out.println();
            }
        }
    }

    public void execute(String sql) throws SQLException {

        try (
                Connection connection = connect();
                Statement statement = connection.createStatement()
        ) {
            statement.execute(sql);
        }
    }
    private String escapeCsv(String value) {

        if (value == null) {
            return "";
        }

        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
    public void exportCsv(String fileName, String sql)
            throws SQLException, IOException {

        Path directory = Path.of("results");

        Files.createDirectories(directory);

        Path file = directory.resolve(fileName);

        try (
                Connection connection = connect();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql);

                BufferedWriter writer = Files.newBufferedWriter(
                        file, StandardCharsets.UTF_8
                )
        ) {

            ResultSetMetaData metadata = result.getMetaData();

            int columns = metadata.getColumnCount();

            for (int i = 1; i <= columns; i++) {

                if (i > 1) {
                    writer.write(",");
                }

                writer.write(
                        escapeCsv(metadata.getColumnLabel(i))
                );
            }

            writer.newLine();

            long rows = 0;

            while (result.next()) {

                for (int i = 1; i <= columns; i++) {

                    if (i > 1) {
                        writer.write(",");
                    }

                    writer.write(
                            escapeCsv(result.getString(i))
                    );
                }

                writer.newLine();

                rows++;
            }

            System.out.println(
                    "Сохранено: " + fileName
                            + " | Строк: " + rows
            );
        }
    }
}