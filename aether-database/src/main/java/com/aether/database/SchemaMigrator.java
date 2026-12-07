package com.aether.database;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Generic versioned DDL migrator storing schema versions in {@code <prefix>schema_version} (legacy
 * single-namespace) or {@code <prefix>schema_versions} (multi-namespace for core + independent addons),
 * applying ordered {@link SchemaMigration} steps inside transactions.
 */
public final class SchemaMigrator {

    private SchemaMigrator() {
    }

    public static int migrate(AetherDatabase database, List<SchemaMigration> migrations) throws SQLException {
        return database.withTransaction(conn -> migrate(conn, database.dialect(), database.tablePrefix(), migrations));
    }

    /**
     * Runs ordered migrations isolated under {@code namespace} (e.g. {@code "core"}, {@code "as_warps"},
     * {@code "as_level"}) so core and independent addons can share one {@link AetherDatabase} pool while
     * evolving their own schemas independently.
     */
    public static int migrate(
            AetherDatabase database,
            String namespace,
            List<SchemaMigration> migrations
    ) throws SQLException {
        return database.withTransaction(conn ->
                migrate(conn, database.dialect(), database.tablePrefix(), namespace, migrations));
    }

    public static int migrate(
            Connection conn,
            SqlDialect dialect,
            String tablePrefix,
            String namespace,
            List<SchemaMigration> migrations
    ) throws SQLException {
        String ns = sanitizeNamespace(namespace);
        String verTable = tablePrefix + "schema_versions";
        ensureNamespacedVersionTable(conn, dialect, verTable);

        int current = readNamespacedVersion(conn, verTable, ns);
        List<SchemaMigration> sorted = migrations.stream()
                .sorted(Comparator.comparingInt(SchemaMigration::version))
                .toList();

        for (SchemaMigration step : sorted) {
            if (step.version() > current) {
                step.apply(conn, dialect, tablePrefix);
                upsertNamespacedVersion(conn, dialect, verTable, ns, step.version());
                current = step.version();
            }
        }
        return current;
    }

    public static int currentVersion(
            Connection conn,
            SqlDialect dialect,
            String tablePrefix,
            String namespace
    ) throws SQLException {
        String ns = sanitizeNamespace(namespace);
        String verTable = tablePrefix + "schema_versions";
        ensureNamespacedVersionTable(conn, dialect, verTable);
        return readNamespacedVersion(conn, verTable, ns);
    }

    private static void ensureNamespacedVersionTable(
            Connection conn,
            SqlDialect dialect,
            String verTable
    ) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS " + verTable + " ("
                    + "namespace VARCHAR(64) PRIMARY KEY, "
                    + "version INT NOT NULL, "
                    + "updated_at " + dialect.bigIntType() + " NOT NULL"
                    + ")");
        }
    }

    private static int readNamespacedVersion(Connection conn, String verTable, String ns) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT version FROM " + verTable + " WHERE namespace = ?")) {
            ps.setString(1, ns);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static void upsertNamespacedVersion(
            Connection conn,
            SqlDialect dialect,
            String verTable,
            String ns,
            int version
    ) throws SQLException {
        String sql = dialect.upsertSql(
                verTable,
                List.of("namespace", "version", "updated_at"),
                List.of("namespace"),
                List.of("version", "updated_at")
        );
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ns);
            ps.setInt(2, version);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    public static String sanitizeNamespace(String namespace) {
        Objects.requireNonNull(namespace, "namespace");
        String norm = namespace.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-:]", "_");
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("Schema migration namespace must not be blank");
        }
        return norm.length() > 64 ? norm.substring(0, 64) : norm;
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

    public static boolean indexExists(Connection conn, String tableName, String indexName) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        var tables = new LinkedHashSet<>(List.of(tableName, tableName.toLowerCase(Locale.ROOT),
                tableName.toUpperCase(Locale.ROOT)));
        for (String table : tables) {
            try (ResultSet rows = meta.getIndexInfo(conn.getCatalog(), conn.getSchema(), table, false, false)) {
                while (rows.next()) {
                    if (indexName.equalsIgnoreCase(rows.getString("INDEX_NAME"))
                            && tableName.equalsIgnoreCase(rows.getString("TABLE_NAME"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static boolean ensureIndex(Connection conn, SqlDialect dialect, String tableName, String indexName,
                                      boolean unique, String... columns) throws SQLException {
        requireIdentifier(tableName);
        requireIdentifier(indexName);
        if (columns.length == 0) {
            throw new IllegalArgumentException("An index requires at least one column");
        }
        for (String column : columns) {
            requireIdentifier(column.replaceFirst(" (?i:ASC|DESC)$", ""));
        }
        if (indexExists(conn, tableName, indexName)) {
            return false;
        }
        String conditional = dialect == SqlDialect.MYSQL ? "" : "IF NOT EXISTS ";
        try (Statement statement = conn.createStatement()) {
            statement.execute("CREATE " + (unique ? "UNIQUE " : "") + "INDEX " + conditional + indexName
                    + " ON " + tableName + " (" + String.join(", ", columns) + ")");
        } catch (SQLException ex) {
            if (dialect == SqlDialect.MYSQL && ex.getErrorCode() == 1061 && indexExists(conn, tableName, indexName)) {
                return false;
            }
            throw ex;
        }
        return true;
    }

    private static void requireIdentifier(String identifier) {
        if (!identifier.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + identifier);
        }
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
