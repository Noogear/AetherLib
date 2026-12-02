package com.aether.database;

import org.jetbrains.annotations.Nullable;

/**
 * Immutable database connection configuration record (directly bindable by {@code aether-config}
 * or constructed programmatically).
 */
public record DatabaseConfig(
        DatabaseType type,
        String file,
        String host,
        int port,
        String database,
        String username,
        String password,
        String tablePrefix,
        int maxPoolSize,
        long connectionTimeoutMs,
        @Nullable String extraParams
) {
    public DatabaseConfig {
        type = type != null ? type : DatabaseType.SQLITE;
        file = (file == null || file.isBlank()) ? "data/storage.db" : file.trim();
        host = (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
        port = port > 0 ? port : defaultPort(type);
        database = (database == null || database.isBlank()) ? "minecraft" : database.trim();
        username = username != null ? username : "root";
        password = password != null ? password : "";
        tablePrefix = sanitizePrefix(tablePrefix);
        maxPoolSize = maxPoolSize > 0 ? maxPoolSize : (type == DatabaseType.SQLITE ? 1 : 8);
        connectionTimeoutMs = connectionTimeoutMs > 0L ? connectionTimeoutMs : 10_000L;
    }

    public static DatabaseConfig from(
            @Nullable String rawType,
            @Nullable String file,
            @Nullable String host,
            int port,
            @Nullable String database,
            @Nullable String username,
            @Nullable String password,
            @Nullable String tablePrefix,
            boolean useSsl,
            boolean allowPublicKeyRetrieval,
            int maxPoolSize,
            String defaultPrefix
    ) {
        String norm = rawType == null ? "SQLITE" : rawType.trim().toUpperCase(java.util.Locale.ROOT);
        DatabaseType resolvedType = switch (norm) {
            case "MYSQL" -> DatabaseType.MYSQL;
            case "MARIADB" -> DatabaseType.MARIADB;
            case "POSTGRESQL", "POSTGRES" -> DatabaseType.POSTGRESQL;
            default -> DatabaseType.SQLITE;
        };
        String effectivePrefix = (tablePrefix == null || tablePrefix.isBlank()) ? defaultPrefix : tablePrefix;
        String extraParams = switch (resolvedType) {
            case SQLITE -> null;
            case POSTGRESQL -> useSsl ? "ssl=true&reWriteBatchedInserts=true" : "reWriteBatchedInserts=true";
            case MYSQL, MARIADB -> "useSSL=" + useSsl
                    + "&allowPublicKeyRetrieval=" + allowPublicKeyRetrieval
                    + "&rewriteBatchedStatements=true&characterEncoding=utf8";
        };
        return new DatabaseConfig(
                resolvedType, file, host, port, database, username, password,
                effectivePrefix, maxPoolSize, 10_000L, extraParams
        );
    }

    public static DatabaseConfig sqlite(String file, String tablePrefix) {
        return new DatabaseConfig(
                DatabaseType.SQLITE, file, "127.0.0.1", 0, "sqlite", "", "", tablePrefix, 1, 10_000L, null
        );
    }

    public static int defaultPort(DatabaseType type) {
        return switch (type) {
            case POSTGRESQL -> 5432;
            case MYSQL, MARIADB -> 3306;
            case SQLITE -> 0;
        };
    }

    public static String sanitizePrefix(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0, len = raw.length(); i < len; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            } else if (c >= 'A' && c <= 'Z') {
                sb.append((char) (c + 32));
            }
        }
        return sb.toString();
    }
}
