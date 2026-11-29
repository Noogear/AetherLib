package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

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
        file = (file == null || file.isBlank()) ? "data.db" : file.trim();
        host = (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
        port = port > 0 ? port : defaultPort(type);
        database = (database == null || database.isBlank()) ? "minecraft" : database.trim();
        username = username != null ? username : "root";
        password = password != null ? password : "";
        tablePrefix = sanitizePrefix(tablePrefix);
        maxPoolSize = maxPoolSize > 0 ? maxPoolSize : (type == DatabaseType.SQLITE ? 1 : 8);
        connectionTimeoutMs = connectionTimeoutMs > 0L ? connectionTimeoutMs : 10_000L;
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
        String cleaned = raw.trim().replaceAll("[^a-zA-Z0-9_]", "");
        return cleaned.toLowerCase(Locale.ROOT);
    }
}
