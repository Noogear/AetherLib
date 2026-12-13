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
        @Comment("数据库存储类型：SQLITE（单服默认）/ MYSQL / MARIADB / POSTGRESQL")
        @Default("SQLITE") String type,
        @Comment("SQLite 本地数据库文件路径（相对于插件数据目录）")
        @Default("data/storage.db") String file,
        @Comment("远程数据库服务器地址（仅 MYSQL / MARIADB / POSTGRESQL 生效）")
        @Default("127.0.0.1") String host,
        @Comment("远程数据库端口（MySQL/MariaDB 默认 3306，PostgreSQL 默认 5432）")
        @Range(min = 1, max = 65535, clamp = true)
        @Default("3306") int port,
        @Comment("远程数据库名称")
        @Default("aether") String database,
        @Comment("数据库登录用户名")
        @Default("root") String username,
        @Comment("数据库登录密码")
        @Default("") String password,
        @Comment("数据表名前缀（多服共用同一数据库时建议区分）")
        @Default("aether_") String tablePrefix,
        @Comment("远程数据库连接是否启用 SSL 加密")
        @Default("false") boolean useSsl,
        @Comment("是否允许公钥检索（MySQL 8+ 未启用 SSL 时通常需保持 true）")
        @Default("true") boolean allowPublicKeyRetrieval,
        @Comment("最大数据库连接数（仅远程数据库生效；SQLite 固定为单连接）")
        @Range(min = 1, max = 64, clamp = true)
        @Default("8") int maxPoolSize,
        @Comment("定时自动保存间隔（单位：tick，20 tick = 1 秒；0 表示关闭）")
        @Range(min = 0, max = 72000, clamp = true)
        @Default("1200") long autoSaveIntervalTicks,
        @Comment("获取数据库连接超时时间（毫秒，一般保持默认）")
        @Range(min = 1000, max = 120000, clamp = true)
        @Default("10000") long connectionTimeoutMs,
        @Comment("单个连接最大存活时间（毫秒，应略小于数据库服务端超时设置）")
        @Range(min = 30000, max = 86400000, clamp = true)
        @Default("1800000") long maxLifetimeMs,
        @Comment("空闲连接回收时间（毫秒）")
        @Range(min = 10000, max = 86400000, clamp = true)
        @Default("600000") long idleTimeoutMs,
        @Comment("连接保活检测间隔（毫秒，0 表示关闭）")
        @Range(min = 0, max = 3600000, clamp = true)
        @Default("0") long keepaliveTimeMs,
        @Comment("最小空闲连接数（-1 表示与最大连接数一致）")
        @Range(min = -1, max = 64, clamp = true)
        @Default("-1") int minimumIdle,
        @Comment("连接超时未归还告警阈值（毫秒，0 表示关闭）")
        @Range(min = 0, max = 600000, clamp = true)
        @Default("30000") long leakDetectionThresholdMs,
        @Comment("SQLite 日志模式：WAL（推荐）/ DELETE / TRUNCATE / PERSIST / MEMORY / OFF（网络盘环境建议用 DELETE）")
        @Default("WAL") String sqliteJournalMode,
        @Comment("SQLite 文件被占用时的最大等待时间（毫秒）")
        @Range(min = 0, max = 60000, clamp = true)
        @Default("5000") int sqliteBusyTimeoutMs,
        @Comment("附加数据库连接参数（键值映射，如超时或字符集选项；一般留空）")
        Map<String, String> jdbcParams,
        @Comment("数据库 SSL 验证模式（可选，留空按 use-ssl 决定；如 DISABLED / PREFERRED / REQUIRED / VERIFY_CA / VERIFY_IDENTITY）")
        @Default("") String sslMode,
        @Comment("UUID storage: BINARY_16 or CHAR_36 (PostgreSQL uses native UUID)")
        @Default("BINARY_16") String uuidStorageMode,
        @Comment("SQLite 是否开启外键约束检查（PRAGMA foreign_keys；无外键表可设为 false 略微提速）")
        @Default("true") boolean sqliteForeignKeys,
        @Comment("SQLite WAL 自动 checkpoint 阈值（页数，默认 4000 ≈ 16MB，减少大批量写入毛刺；0 关闭）")
        @Range(min = 0, max = 100000, clamp = true)
        @Default("4000") int sqliteWalAutocheckpoint,
        @Comment("SQLite 跨调用 Group Commit 合并窗口（毫秒，默认 10ms）")
        @Range(min = 1, max = 500, clamp = true)
        @Default("10") long sqliteGroupCommitMs,
        @Comment("SQLite 跨调用 Group Commit 单事务最大合并操作数（默认 2048）")
        @Range(min = 1, max = 16384, clamp = true)
        @Default("2048") int sqliteGroupCommitMaxBatch
) {
    public record ConnectionTarget(String type, String file, String host, int port, String database, String username, String password, String tablePrefix) {}
    public record PoolConfig(int maxPoolSize, long connectionTimeoutMs, long maxLifetimeMs, long idleTimeoutMs, long keepaliveTimeMs, int minimumIdle, long leakDetectionThresholdMs) {}
    public record SqliteConfig(String journalMode, int busyTimeoutMs, boolean foreignKeys, int walAutocheckpoint, long groupCommitMs, int groupCommitMaxBatch, MemoryProfile memoryProfile) {}
    public record SslConfig(boolean useSsl, boolean allowPublicKeyRetrieval, String sslMode) {}

    public ConnectionTarget target() {
        return new ConnectionTarget(type, file, host, port, database, username, password, tablePrefix);
    }

    public PoolConfig pool() {
        return new PoolConfig(maxPoolSize, connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle, leakDetectionThresholdMs);
    }

    public SqliteConfig sqlite() {
        return new SqliteConfig(sqliteJournalMode, sqliteBusyTimeoutMs, sqliteForeignKeys, sqliteWalAutocheckpoint, sqliteGroupCommitMs, sqliteGroupCommitMaxBatch, MemoryProfile.fromProperty());
    }

    public SslConfig ssl() {
        return new SslConfig(useSsl, allowPublicKeyRetrieval, sslMode);
    }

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
        uuidStorageMode = uuidStorageMode == null || uuidStorageMode.isBlank() ? "BINARY_16"
                : UuidStorageMode.valueOf(uuidStorageMode.trim().toUpperCase(Locale.ROOT)).name();
        if (sqliteWalAutocheckpoint < 0) {
            sqliteWalAutocheckpoint = 4000;
        }
        if (sqliteGroupCommitMs < 1L) {
            sqliteGroupCommitMs = 10L;
        }
        if (sqliteGroupCommitMaxBatch < 1) {
            sqliteGroupCommitMaxBatch = 2048;
        }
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
            Map<String, String> jdbcParams,
            String sslMode,
            String uuidStorageMode
    ) {
        this(
                type, file, host, port, database, username, password, tablePrefix,
                useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs,
                minimumIdle, leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs,
                jdbcParams, sslMode, uuidStorageMode, true, 4000, 10L, 2048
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
                jdbcParams, "", "BINARY_16"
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

    public SqlDialect dialect() {
        return SqlDialect.parse(type);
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
        return port > 0 ? port : dialect().defaultPort();
    }

    public int effectivePoolSize() {
        return dialect() == SqlDialect.SQLITE ? 1 : Math.max(1, maxPoolSize);
    }

    public UuidStorageMode uuidMode() {
        return UuidStorageMode.valueOf(uuidStorageMode);
    }

    public DatabaseConfig withDefaultPrefix(String defaultPrefix) {
        if (tablePrefix != null && !tablePrefix.isBlank()) {
            return this;
        }
        return new DatabaseConfig(
                type, file, host, port, database, username, password,
                defaultPrefix, useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode, uuidStorageMode,
                sqliteForeignKeys, sqliteWalAutocheckpoint, sqliteGroupCommitMs, sqliteGroupCommitMaxBatch
        );
    }

    public DatabaseConfig withFile(String newFile) {
        return new DatabaseConfig(
                type, newFile, host, port, database, username, password,
                tablePrefix, useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode, uuidStorageMode,
                sqliteForeignKeys, sqliteWalAutocheckpoint, sqliteGroupCommitMs, sqliteGroupCommitMaxBatch
        );
    }

    public DatabaseConfig withMinPoolSize(int minPoolSize) {
        if (maxPoolSize >= minPoolSize) {
            return this;
        }
        return new DatabaseConfig(
                type, file, host, port, database, username, password,
                tablePrefix, useSsl, allowPublicKeyRetrieval, minPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode, uuidStorageMode,
                sqliteForeignKeys, sqliteWalAutocheckpoint, sqliteGroupCommitMs, sqliteGroupCommitMaxBatch
        );
    }

    public DatabaseConfig withSqliteForeignKeys(boolean enabled) {
        if (sqliteForeignKeys == enabled) {
            return this;
        }
        return new DatabaseConfig(
                type, file, host, port, database, username, password,
                tablePrefix, useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode, uuidStorageMode,
                enabled, sqliteWalAutocheckpoint, sqliteGroupCommitMs, sqliteGroupCommitMaxBatch
        );
    }

    public DatabaseConfig withSqliteWalAutocheckpoint(int pages) {
        return new DatabaseConfig(
                type, file, host, port, database, username, password,
                tablePrefix, useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode, uuidStorageMode,
                sqliteForeignKeys, pages, sqliteGroupCommitMs, sqliteGroupCommitMaxBatch
        );
    }

    public DatabaseConfig withSqliteGroupCommit(long windowMs, int maxBatch) {
        return new DatabaseConfig(
                type, file, host, port, database, username, password,
                tablePrefix, useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode, uuidStorageMode,
                sqliteForeignKeys, sqliteWalAutocheckpoint, windowMs, maxBatch
        );
    }

    public DatabaseConfig withUuidStorageMode(UuidStorageMode mode) {
        return new DatabaseConfig(
                type, file, host, port, database, username, password,
                tablePrefix, useSsl, allowPublicKeyRetrieval, maxPoolSize, autoSaveIntervalTicks,
                connectionTimeoutMs, maxLifetimeMs, idleTimeoutMs, keepaliveTimeMs, minimumIdle,
                leakDetectionThresholdMs, sqliteJournalMode, sqliteBusyTimeoutMs, jdbcParams, sslMode, mode.name(),
                sqliteForeignKeys, sqliteWalAutocheckpoint, sqliteGroupCommitMs, sqliteGroupCommitMaxBatch
        );
    }

    public static DatabaseConfig defaults(String pluginSlug) {
        return defaults(pluginSlug, "SQLITE", "data/storage.db", 8);
    }

    public static DatabaseConfig defaults(String pluginSlug, String type, String file, int maxPoolSize) {
        String slug = (pluginSlug == null || pluginSlug.isBlank()) ? "aether" : pluginSlug.toLowerCase(Locale.ROOT);
        int defaultPort = SqlDialect.parse(type).defaultPort();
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
