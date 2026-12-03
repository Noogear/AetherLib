package com.aether.database;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Range;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Unified immutable database configuration record shared across config binding ({@code aether-config})
 * and JDBC persistence ({@link AetherDatabase}).
 */
public record DatabaseConfig(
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
        @Default("1200") long autoSaveIntervalTicks,
        @Range(min = 1000, max = 120000, clamp = true)
        @Default("10000") long connectionTimeoutMs,
        @Range(min = 30000, max = 86400000, clamp = true)
        @Default("1800000") long maxLifetimeMs,
        @Range(min = 10000, max = 86400000, clamp = true)
        @Default("600000") long idleTimeoutMs,
        @Range(min = 0, max = 3600000, clamp = true)
        @Default("0") long keepaliveTimeMs,
        @Range(min = -1, max = 64, clamp = true)
        @Default("-1") int minimumIdle,
        @Range(min = 0, max = 600000, clamp = true)
        @Default("30000") long leakDetectionThresholdMs,
        @Comment("SQLite journal_mode PRAGMA: WAL / DELETE / TRUNCATE / PERSIST / MEMORY / OFF (use DELETE on NFS)")
        @Default("WAL") String sqliteJournalMode,
        @Range(min = 0, max = 60000, clamp = true)
        @Default("5000") int sqliteBusyTimeoutMs,
        @Comment("Optional extra JDBC / Hikari dataSource properties (e.g. socketTimeout)")
        Map<String, String> jdbcParams,
        @Comment("Optional database SSL mode (e.g. DISABLED, PREFERRED, REQUIRED, VERIFY_CA, VERIFY_IDENTITY)")
        @Default("") String sslMode
) {
    private static final Set<String> ALLOWED_SQLITE_JOURNAL_MODES =
            Set.of("WAL", "DELETE", "TRUNCATE", "PERSIST", "MEMORY", "OFF");

    public DatabaseConfig {
        type = (type == null || type.isBlank()) ? "SQLITE" : type.trim().toUpperCase(Locale.ROOT);
        file = (file == null || file.isBlank()) ? "data/storage.db" : file.trim();
        host = (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
        if (port <= 0 || port > 65535) {
            port = ("POSTGRESQL".equals(type) || "POSTGRES".equals(type)) ? 5432 : 3306;
        }
        database = (database == null || database.isBlank()) ? "aether" : database.trim();
        username = (username == null || username.isBlank()) ? "root" : username;
        password = password != null ? password : "";
        tablePrefix = tablePrefix != null ? tablePrefix : "aether_";
        if (maxPoolSize < 1) {
            maxPoolSize = 8;
        }
        if (autoSaveIntervalTicks < 0L) {
            autoSaveIntervalTicks = 1200L;
        }
        if (connectionTimeoutMs < 1000L) {
            connectionTimeoutMs = 10_000L;
        }
        if (maxLifetimeMs < 30_000L) {
            maxLifetimeMs = 1_800_000L;
        }
        if (idleTimeoutMs < 10_000L) {
            idleTimeoutMs = 600_000L;
        }
        if (keepaliveTimeMs < 0L) {
            keepaliveTimeMs = 0L;
        }
        if (minimumIdle < -1) {
            minimumIdle = -1;
        }
        if (leakDetectionThresholdMs < 0L) {
            leakDetectionThresholdMs = 0L;
        }
        String normJournal = (sqliteJournalMode == null || sqliteJournalMode.isBlank())
                ? "WAL"
                : sqliteJournalMode.trim().toUpperCase(Locale.ROOT);
        sqliteJournalMode = ALLOWED_SQLITE_JOURNAL_MODES.contains(normJournal) ? normJournal : "WAL";
        if (sqliteBusyTimeoutMs < 0) {
            sqliteBusyTimeoutMs = 5000;
        }
        if (jdbcParams == null || jdbcParams.isEmpty()) {
            jdbcParams = Map.of();
        } else {
            Map<String, String> clean = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : jdbcParams.entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                    clean.put(e.getKey().trim(), e.getValue().trim());
                }
            }
            jdbcParams = Collections.unmodifiableMap(clean);
        }
        sslMode = sslMode != null ? sslMode.trim() : "";
    }

    public DatabaseConfig(
            String type,
            String file,
            String host,
            int port,
            String database,
            String username,
            String password,
            String tablePrefix,
            boolean useSsl,
            boolean allowPublicKeyRetrieval,
            int maxPoolSize,
            long autoSaveIntervalTicks,
            long connectionTimeoutMs,
            long maxLifetimeMs,
            long idleTimeoutMs,
            long keepaliveTimeMs,
            int minimumIdle,
            long leakDetectionThresholdMs,
            String sqliteJournalMode,
            int sqliteBusyTimeoutMs,
            Map<String, String> jdbcParams
    ) {
        this(
                type, file, host, port, database, username, password, tablePrefix,
                useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs,
                minimumIdle, leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs,
                jdbcParams, ""
        );
    }

    public DatabaseConfig(
            String type,
            String file,
            String host,
            int port,
            String database,
            String username,
            String password,
            String tablePrefix,
            boolean useSsl,
            boolean allowPublicKeyRetrieval,
            int maxPoolSize,
            long autoSaveIntervalTicks
    ) {
        this(
                type, file, host, port, database, username, password, tablePrefix,
                useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                10_000L, 1_800_000L, 600_000L, 0L, -1, 30_000L, "WAL", 5000, Map.of()
        );
    }

    public String normalizedType() {
        return type == null ? "SQLITE" : type.trim().toUpperCase(Locale.ROOT);
    }

    public DatabaseType databaseType() {
        return parseDatabaseType(type);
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

    public String sanitizedTablePrefix() {
        return sanitizePrefix(tablePrefix);
    }

    public int effectivePort() {
        return port > 0 ? port : defaultPort(databaseType());
    }

    public int effectivePoolSize() {
        return databaseType() == DatabaseType.SQLITE ? 1 : Math.max(1, maxPoolSize);
    }

    public @Nullable String jdbcExtraParams() {
        return switch (databaseType()) {
            case SQLITE -> null;
            case POSTGRESQL -> {
                StringBuilder sb = new StringBuilder();
                if (sslMode != null && !sslMode.isBlank()) {
                    sb.append("sslmode=").append(sslMode.toLowerCase(Locale.ROOT)).append('&');
                } else if (useSsl) {
                    sb.append("ssl=true&");
                }
                sb.append("reWriteBatchedInserts=true");
                yield sb.toString();
            }
            case MYSQL, MARIADB -> {
                StringBuilder sb = new StringBuilder();
                sb.append("useSSL=").append(useSsl);
                if (sslMode != null && !sslMode.isBlank()) {
                    sb.append("&sslMode=").append(sslMode);
                }
                sb.append("&allowPublicKeyRetrieval=").append(allowPublicKeyRetrieval)
                        .append("&rewriteBatchedStatements=true&characterEncoding=utf8");
                yield sb.toString();
            }
        };
    }

    public DatabaseConfig withDefaultPrefix(String defaultPrefix) {
        if (tablePrefix != null && !tablePrefix.isBlank()) {
            return this;
        }
        return new DatabaseConfig(
                type, file, host, port, database, username, password,
                defaultPrefix, useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode
        );
    }

    public static DatabaseConfig defaults(String pluginSlug) {
        return defaults(pluginSlug, "SQLITE", "data/storage.db", 8);
    }

    public static DatabaseConfig defaults(String pluginSlug, String type, String file, int maxPoolSize) {
        String slug = (pluginSlug == null || pluginSlug.isBlank()) ? "aether" : pluginSlug.toLowerCase(Locale.ROOT);
        int defaultPort = defaultPort(parseDatabaseType(type));
        return new DatabaseConfig(
                type, file, "127.0.0.1", defaultPort > 0 ? defaultPort : 3306,
                slug, "root", "", slug + "_",
                false, true, maxPoolSize, 1200L
        );
    }

    public static DatabaseConfig sqlite(String file, String tablePrefix) {
        return new DatabaseConfig(
                "SQLITE", file, "127.0.0.1", 3306, "sqlite", "root", "", tablePrefix,
                false, true, 1, 1200L
        );
    }

    public static DatabaseType parseDatabaseType(@Nullable String rawType) {
        String norm = rawType == null ? "SQLITE" : rawType.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "MYSQL" -> DatabaseType.MYSQL;
            case "MARIADB" -> DatabaseType.MARIADB;
            case "POSTGRESQL", "POSTGRES" -> DatabaseType.POSTGRESQL;
            default -> DatabaseType.SQLITE;
        };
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
