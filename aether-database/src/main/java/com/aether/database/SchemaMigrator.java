package com.aether.database;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Generic versioned DDL migrator storing schema version in {@code <prefix>schema_version}
 * and applying ordered {@link SchemaMigration} steps inside transactions.
 */
public final class SchemaMigrator {

    private SchemaMigrator() {
    }

    public static int migrate(AetherDatabase database, List<SchemaMigration> migrations) throws SQLException {
        return database.withTransaction(conn -> migrate(conn, database.dialect(), database.tablePrefix(), migrations));
    }

    public static int migrate(
            Connection conn,
            SqlDialect dialect,
            String tablePrefix,
            List<SchemaMigration> migrations
    ) throws SQLException {
        String verTable = tablePrefix + "schema_version";
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS " + verTable + " ("
                    + "id INT PRIMARY KEY, "
                    + "version INT NOT NULL"
                    + ")");
        }

        int current = 0;
        try (PreparedStatement ps = conn.prepareStatement("SELECT version FROM " + verTable + " WHERE id = 1");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                current = rs.getInt(1);
            }
        }

        List<SchemaMigration> sorted = migrations.stream()
                .sorted(Comparator.comparingInt(SchemaMigration::version))
                .toList();

        for (SchemaMigration step : sorted) {
            if (step.version() > current) {
                step.apply(conn, dialect, tablePrefix);
                upsertVersion(conn, dialect, verTable, step.version());
                current = step.version();
            }
        }
        return current;
    }

    public static boolean columnExists(Connection conn, String tableName, String columnName) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        String[] tableCandidates = {tableName, tableName.toLowerCase(Locale.ROOT), tableName.toUpperCase(Locale.ROOT)};
        String[] colCandidates = {columnName, columnName.toLowerCase(Locale.ROOT), columnName.toUpperCase(Locale.ROOT)};
        for (String t : tableCandidates) {
            for (String c : colCandidates) {
                try (ResultSet rs = meta.getColumns(null, null, t, c)) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void upsertVersion(Connection conn, SqlDialect dialect, String verTable, int version) throws SQLException {
        String sql = dialect.upsertSql(verTable, List.of("id", "version"), List.of("id"), List.of("version"));
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, 1);
            ps.setInt(2, version);
            ps.executeUpdate();
        }
    }
}
