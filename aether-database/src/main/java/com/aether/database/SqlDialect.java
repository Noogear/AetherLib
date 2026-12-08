package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Cross-dialect SQL type mapping and portable DML helpers covering SQLite, MySQL 8+, MariaDB 10.6+, and PostgreSQL 14+.
 */
public enum SqlDialect {
    SQLITE,
    MYSQL,
    MARIADB,
    POSTGRESQL;

    public static SqlDialect parse(@Nullable String rawType) {
        String norm = rawType == null ? "SQLITE" : rawType.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (norm) {
            case "MYSQL" -> MYSQL;
            case "MARIADB" -> MARIADB;
            case "POSTGRESQL", "POSTGRES" -> POSTGRESQL;
            default -> SQLITE;
        };
    }

    public int defaultPort() {
        return switch (this) {
            case POSTGRESQL -> 5432;
            case MYSQL, MARIADB -> 3306;
            case SQLITE -> 0;
        };
    }

    public String uuidType(UuidStorageMode mode) {
        if (this == POSTGRESQL) {
            return "UUID";
        }
        if (mode == UuidStorageMode.CHAR_36) {
            return this == SQLITE ? "TEXT" : "CHAR(36)";
        }
        return this == SQLITE ? "BLOB" : "BINARY(16)";
    }

    public String varcharType(int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("VARCHAR length must be positive: " + length);
        }
        return this == SQLITE ? "TEXT" : "VARCHAR(" + length + ")";
    }

    public String textType() {
        return switch (this) {
            case SQLITE, POSTGRESQL -> "TEXT";
            case MYSQL, MARIADB -> "MEDIUMTEXT";
        };
    }

    public String longTextType() {
        return switch (this) {
            case SQLITE, POSTGRESQL -> "TEXT";
            case MYSQL, MARIADB -> "LONGTEXT";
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

    public String booleanType() {
        return switch (this) {
            case SQLITE -> "INTEGER";
            case MYSQL, MARIADB -> "TINYINT(1)";
            case POSTGRESQL -> "BOOLEAN";
        };
    }

    public String intType() {
        return switch (this) {
            case SQLITE, POSTGRESQL -> "INTEGER";
            case MYSQL, MARIADB -> "INT";
        };
    }

    public String bigIntType() {
        return switch (this) {
            case SQLITE -> "INTEGER";
            case MYSQL, MARIADB, POSTGRESQL -> "BIGINT";
        };
    }

    public String floatType() {
        return switch (this) {
            case SQLITE, POSTGRESQL -> "REAL";
            case MYSQL, MARIADB -> "FLOAT";
        };
    }

    public String doubleType() {
        return switch (this) {
            case SQLITE -> "REAL";
            case MYSQL, MARIADB -> "DOUBLE";
            case POSTGRESQL -> "DOUBLE PRECISION";
        };
    }

    public String autoIncrementPrimaryKey() {
        return switch (this) {
            case SQLITE -> "INTEGER PRIMARY KEY AUTOINCREMENT";
            case MYSQL, MARIADB -> "BIGINT AUTO_INCREMENT PRIMARY KEY";
            case POSTGRESQL -> "BIGSERIAL PRIMARY KEY";
        };
    }

    public boolean supportsReturningOnInsert() {
        return this != MYSQL;
    }

    /**
     * Generates a portable UPSERT statement across SQLite, PostgreSQL, MySQL 8.0.19+ ({@code AS _v}), and MariaDB.
     */
    public String upsertSql(
            String table,
            List<String> allColumns,
            List<String> conflictKeys,
            List<String> updateColumns
    ) {
        return upsertSql(table, allColumns, conflictKeys, updateColumns, this == MYSQL);
    }

    /**
     * Generates a portable UPSERT statement with explicit control over MySQL 8.0.19+ row-alias syntax.
     */
    public String upsertSql(
            String table,
            List<String> allColumns,
            List<String> conflictKeys,
            List<String> updateColumns,
            boolean mysqlRowAlias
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
        if (updateColumns.isEmpty()) {
            return "INSERT IGNORE INTO " + table + " (" + cols + ") VALUES (" + placeholders + ")";
        }
        boolean useAlias = this == MYSQL && mysqlRowAlias;
        String sets = updateColumns.stream()
                .map(c -> c + (useAlias ? " = _v." + c : " = VALUES(" + c + ")"))
                .collect(Collectors.joining(", "));
        return "INSERT INTO " + table + " (" + cols + ") VALUES (" + placeholders + ") "
                + (useAlias ? "AS _v " : "") + "ON DUPLICATE KEY UPDATE " + sets;
    }

    /**
     * Determines whether a MySQL server version supports {@code INSERT ... VALUES (...) AS _v ON DUPLICATE KEY UPDATE}
     * (introduced in MySQL 8.0.19).
     */
    public static boolean supportsMysqlRowAlias(int major, int minor, @Nullable String productVersion) {
        if (major > 8) {
            return true;
        }
        if (major < 8) {
            return false;
        }
        if (minor > 0) {
            return true;
        }
        if (productVersion == null || productVersion.isBlank()) {
            return true;
        }
        int firstDot = productVersion.indexOf('.');
        int secondDot = firstDot >= 0 ? productVersion.indexOf('.', firstDot + 1) : -1;
        if (secondDot < 0) {
            return false;
        }
        int patch = 0;
        int i = secondDot + 1;
        boolean found = false;
        while (i < productVersion.length()) {
            char c = productVersion.charAt(i);
            if (c < '0' || c > '9') {
                break;
            }
            found = true;
            patch = patch * 10 + (c - '0');
            i++;
        }
        return found && patch >= 19;
    }
}
