package com.aether.database;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Shared SQL backup, row-snapshot extraction, and backup-retention utility for Aether plugins.
 */
public final class DatabaseBackupHelper {

    public static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private DatabaseBackupHelper() {
    }

    public static String resolveBackupFileName(String prefix, String optionalName, String extension) {
        String ext = extension.startsWith(".") ? extension : "." + extension;
        String base = (optionalName != null && !optionalName.isBlank())
                ? optionalName.trim().replaceAll("[^a-zA-Z0-9._-]", "_")
                : prefix + "-" + TIMESTAMP_FORMAT.format(Instant.now()) + ext;
        return base.endsWith(ext) ? base : base + ext;
    }

    /**
     * Executes an online SQLite {@code VACUUM INTO} snapshot backup using a managed {@link AetherDatabase} session.
     */
    public static Path backupSqliteOnline(AetherDatabase database, Path targetFile) throws SQLException, IOException {
        Path parent = targetFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.deleteIfExists(targetFile);
        String escapedPath = targetFile.toAbsolutePath().toString().replace("'", "''");
        database.writeVoid(session -> {
            try (Statement st = session.rawConnection().createStatement()) {
                st.execute("VACUUM INTO '" + escapedPath + "'");
            }
        });
        return targetFile;
    }

    public static Path backupSqliteOnline(Connection connection, Path targetFile) throws SQLException, IOException {
        Path parent = targetFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.deleteIfExists(targetFile);
        String escapedPath = targetFile.toAbsolutePath().toString().replace("'", "''");
        try (Statement st = connection.createStatement()) {
            st.execute("VACUUM INTO '" + escapedPath + "'");
        }
        return targetFile;
    }

    public static List<Map<String, Object>> queryRowsAsMaps(SqlReadSession session, String sql) throws SQLException {
        return queryRowsAsMaps(session.rawConnection(), sql);
    }

    public static List<Map<String, Object>> queryRowsAsMaps(Connection connection, String sql) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData meta = rs.getMetaData();
            int cols = meta.getColumnCount();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>(cols);
                for (int i = 1; i <= cols; i++) {
                    String colName = meta.getColumnLabel(i);
                    Object val = rs.getObject(i);
                    if (val instanceof byte[] bytes) {
                        row.put(colName, Base64.getEncoder().encodeToString(bytes));
                    } else {
                        row.put(colName, val);
                    }
                }
                rows.add(row);
            }
        }
        return rows;
    }

    public static int pruneOldBackups(Path backupsDir, String extension, int keepCount) throws IOException {
        if (keepCount <= 0 || !Files.isDirectory(backupsDir)) {
            return 0;
        }
        String ext = extension.startsWith(".") ? extension : "." + extension;
        List<Path> files;
        try (Stream<Path> stream = Files.list(backupsDir)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(ext))
                    .sorted(Comparator.comparingLong(DatabaseBackupHelper::lastModifiedSafe).reversed())
                    .toList();
        }
        int deleted = 0;
        for (int i = keepCount; i < files.size(); i++) {
            if (Files.deleteIfExists(files.get(i))) {
                deleted++;
            }
        }
        return deleted;
    }

    private static long lastModifiedSafe(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException ex) {
            return 0L;
        }
    }
}
