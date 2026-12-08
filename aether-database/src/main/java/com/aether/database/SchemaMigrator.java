package com.aether.database;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Declarative multi-namespace schema migrator storing versions in {@code <prefix>schema_versions}.
 */
public final class SchemaMigrator {

    private SchemaMigrator() {
    }

    public static int migrate(AetherDatabase database, List<SchemaMigration> migrations) throws SQLException {
        return migrate(database, "core", migrations);
    }

    /**
     * Runs ordered migrations isolated under {@code namespace} (e.g. {@code "core"}, {@code "as_warps"},
     * {@code "as_bank"}) so core and independent addons can share one {@link AetherDatabase} pool while
     * evolving their own schemas independently.
     */
    public static int migrate(
            AetherDatabase database,
            String namespace,
            List<SchemaMigration> migrations
    ) throws SQLException {
        String ns = sanitizeNamespace(namespace);
        List<SchemaMigration> sorted = migrations.stream()
                .sorted(Comparator.comparingInt(SchemaMigration::version))
                .toList();
        return database.transaction(session -> {
            SqlSession internal = (SqlSession) session;
            String table = database.table("schema_versions");
            ensureVersionTable(internal, database.dialect(), table);
            int current = readVersion(internal, table, ns);
            boolean applied = false;
            for (SchemaMigration step : sorted) {
                if (step.version() > current) {
                    step.apply(session);
                    upsertVersion(internal, database, table, ns, step.version());
                    current = step.version();
                    applied = true;
                }
            }
            if (applied) {
                internal.schemaChanged();
            }
            return current;
        });
    }

    public static int currentVersion(AetherDatabase database, String namespace) throws SQLException {
        String ns = sanitizeNamespace(namespace);
        return database.write(session -> {
            SqlSession internal = (SqlSession) session;
            String table = database.table("schema_versions");
            ensureVersionTable(internal, database.dialect(), table);
            return readVersion(internal, table, ns);
        });
    }

    private static void ensureVersionTable(SqlSession session, SqlDialect dialect, String table) throws SQLException {
        String suffix = dialect == SqlDialect.SQLITE ? " WITHOUT ROWID" : "";
        String sql = "CREATE TABLE IF NOT EXISTS " + table + " ("
                + "namespace " + dialect.varcharType(64) + " PRIMARY KEY, "
                + "version " + dialect.intType() + " NOT NULL, "
                + "updated_at " + dialect.bigIntType() + " NOT NULL"
                + ")" + suffix;
        try (Statement st = session.rawConnection().createStatement()) {
            st.execute(sql);
        }
    }

    private static int readVersion(SqlSession session, String table, String ns) throws SQLException {
        try (var lease = session.prepare("SELECT version FROM " + table + " WHERE namespace = ?")) {
            var ps = lease.statement();
            ps.setString(1, ns);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static void upsertVersion(
            SqlSession session, AetherDatabase db, String table, String ns, int version
    ) throws SQLException {
        String sql = db.dialect().upsertSql(
                table,
                List.of("namespace", "version", "updated_at"),
                List.of("namespace"),
                List.of("version", "updated_at"),
                db.useMysqlRowAlias()
        );
        try (var lease = session.prepare(sql)) {
            var ps = lease.statement();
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
}
