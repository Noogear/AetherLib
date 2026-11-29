package com.aether.database;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Cross-dialect SQL type mapping and upsert helpers covering SQLite, MySQL, MariaDB, and PostgreSQL.
 */
public enum SqlDialect {
    SQLITE,
    MYSQL,
    MARIADB,
    POSTGRESQL;

    public static SqlDialect from(DatabaseType type) {
        return switch (type) {
            case SQLITE -> SQLITE;
            case MYSQL -> MYSQL;
            case MARIADB -> MARIADB;
            case POSTGRESQL -> POSTGRESQL;
        };
    }

    public String blobType() {
        return switch (this) {
            case SQLITE, MYSQL, MARIADB -> "BLOB";
            case POSTGRESQL -> "BYTEA";
        };
    }

    public String longBlobType() {
        return switch (this) {
            case SQLITE -> "BLOB";
            case MYSQL, MARIADB -> "LONGBLOB";
            case POSTGRESQL -> "BYTEA";
        };
    }

    public String textType() {
        return switch (this) {
            case SQLITE, POSTGRESQL -> "TEXT";
            case MYSQL, MARIADB -> "MEDIUMTEXT";
        };
    }

    public String uuidType() {
        return "VARCHAR(36)";
    }

    public String bigIntType() {
        return "BIGINT";
    }

    public String doubleType() {
        return switch (this) {
            case SQLITE -> "REAL";
            case MYSQL, MARIADB -> "DOUBLE";
            case POSTGRESQL -> "DOUBLE PRECISION";
        };
    }

    public String floatType() {
        return switch (this) {
            case SQLITE, POSTGRESQL -> "REAL";
            case MYSQL, MARIADB -> "FLOAT";
        };
    }

    public String autoIncrementPrimaryKey() {
        return switch (this) {
            case SQLITE -> "INTEGER PRIMARY KEY AUTOINCREMENT";
            case MYSQL, MARIADB -> "BIGINT AUTO_INCREMENT PRIMARY KEY";
            case POSTGRESQL -> "BIGSERIAL PRIMARY KEY";
        };
    }

    /**
     * Generates a portable UPSERT statement across SQLite, PostgreSQL, MySQL, and MariaDB.
     *
     * @param table         target table name
     * @param allColumns    ordered list of all columns being inserted
     * @param conflictKeys  primary/unique key columns for conflict resolution
     * @param updateColumns non-key columns updated on conflict
     */
    public String upsertSql(
            String table,
            List<String> allColumns,
            List<String> conflictKeys,
            List<String> updateColumns
    ) {
        String cols = String.join(", ", allColumns);
        String placeholders = allColumns.stream().map(c -> "?").collect(Collectors.joining(", "));
        if (this == SQLITE || this == POSTGRESQL) {
            String keys = String.join(", ", conflictKeys);
            if (updateColumns.isEmpty()) {
                return "INSERT INTO " + table + " (" + cols + ") VALUES (" + placeholders + ") "
                        + "ON CONFLICT(" + keys + ") DO NOTHING";
            }
            String sets = updateColumns.stream()
                    .map(c -> c + " = excluded." + c)
                    .collect(Collectors.joining(", "));
            return "INSERT INTO " + table + " (" + cols + ") VALUES (" + placeholders + ") "
                    + "ON CONFLICT(" + keys + ") DO UPDATE SET " + sets;
        }
        // MySQL / MariaDB
        if (updateColumns.isEmpty()) {
            return "INSERT IGNORE INTO " + table + " (" + cols + ") VALUES (" + placeholders + ")";
        }
        String sets = updateColumns.stream()
                .map(c -> c + " = VALUES(" + c + ")")
                .collect(Collectors.joining(", "));
        return "INSERT INTO " + table + " (" + cols + ") VALUES (" + placeholders + ") "
                + "ON DUPLICATE KEY UPDATE " + sets;
    }
}
