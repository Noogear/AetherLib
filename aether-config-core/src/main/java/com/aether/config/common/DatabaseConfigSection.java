package com.aether.config.common;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Range;

import java.nio.file.Path;
import java.util.Locale;

/**
 * Canonical shared database configuration section for all Aether plugins (Config v2).
 */
public record DatabaseConfigSection(
        @Comment("Storage backend: SQLITE / MYSQL / MARIADB / POSTGRESQL / YAML")
        @Default("SQLITE") String type,
        @Comment("SQLite database file path relative to plugin data directory")
        @Default("data/storage.db") String file,
        @Default("127.0.0.1") String host,
        @Range(min = 1, max = 65535, clamp = true)
        @Default("3306") int port,
        @Default("aether") String database,
        @Default("root") String username,
        @Default("") String password,
        @Default("aether_") String tablePrefix,
        @Default("false") boolean useSsl,
        @Default("true") boolean allowPublicKeyRetrieval,
        @Range(min = 1, max = 64, clamp = true)
        @Default("8") int maxPoolSize,
        @Range(min = 0, max = 72000, clamp = true)
        @Default("1200") long autoSaveIntervalTicks
) {
    public DatabaseConfigSection {
        if (type == null || type.isBlank()) type = "SQLITE";
        type = type.trim().toUpperCase(Locale.ROOT);
        if (file == null || file.isBlank()) file = "data/storage.db";
        if (host == null || host.isBlank()) host = "127.0.0.1";
        if (port <= 0 || port > 65535) port = 3306;
        if (database == null || database.isBlank()) database = "aether";
        if (username == null || username.isBlank()) username = "root";
        if (password == null) password = "";
        if (tablePrefix == null) tablePrefix = "aether_";
        if (maxPoolSize < 1) maxPoolSize = 8;
        if (autoSaveIntervalTicks < 0) autoSaveIntervalTicks = 1200L;
    }

    public String normalizedType() {
        return type == null ? "SQLITE" : type.trim().toUpperCase(Locale.ROOT);
    }

    public boolean isSqlite() {
        return "SQLITE".equals(normalizedType());
    }

    public boolean isYaml() {
        return "YAML".equals(normalizedType());
    }

    public Path resolvedSqlitePath(Path dataDirectory) {
        return dataDirectory.resolve(file).toAbsolutePath().normalize();
    }

    public static DatabaseConfigSection defaults(String pluginSlug) {
        return defaults(pluginSlug, "SQLITE", "data/storage.db", 8);
    }

    public static DatabaseConfigSection defaults(String pluginSlug, String type, String file, int maxPoolSize) {
        String slug = (pluginSlug == null || pluginSlug.isBlank()) ? "aether" : pluginSlug.toLowerCase(Locale.ROOT);
        return new DatabaseConfigSection(
                type, file, "127.0.0.1", 3306,
                slug, "root", "", slug + "_",
                false, true, maxPoolSize, 1200L
        );
    }
}
