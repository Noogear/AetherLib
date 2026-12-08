package com.aether.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Lazy HikariCP adapter isolated from {@link AetherDatabase} so SQLite-only deployments
 * never trigger class loading of {@code com.zaxxer.hikari.*}.
 */
final class HikariPoolSupport {

    interface PoolHandle extends AutoCloseable {
        DataSource dataSource();

        Connection getConnection() throws SQLException;

        boolean isClosed();

        @Override
        void close();
    }

    private HikariPoolSupport() {
    }

    static PoolHandle open(DatabaseConfig config, String poolName) {
        HikariConfig hc = new HikariConfig();
        hc.setPoolName(poolName);
        String protocol = switch (config.dialect()) {
            case MYSQL -> "mysql";
            case MARIADB -> "mariadb";
            case POSTGRESQL -> "postgresql";
            case SQLITE -> throw new IllegalArgumentException("SQLite does not use HikariCP");
        };
        hc.setJdbcUrl("jdbc:" + protocol + "://" + config.host() + ":" + config.effectivePort() + "/" + config.database());
        hc.setUsername(config.username());
        hc.setPassword(config.password());
        hc.setMaximumPoolSize(config.effectivePoolSize());
        if (config.minimumIdle() >= 0) {
            hc.setMinimumIdle(Math.min(config.minimumIdle(), config.effectivePoolSize()));
        }
        hc.setConnectionTimeout(config.connectionTimeoutMs());
        hc.setMaxLifetime(config.maxLifetimeMs());
        hc.setIdleTimeout(config.idleTimeoutMs());
        if (config.keepaliveTimeMs() > 0L) {
            hc.setKeepaliveTime(config.keepaliveTimeMs());
        }
        if (config.leakDetectionThresholdMs() > 0L) {
            hc.setLeakDetectionThreshold(config.leakDetectionThresholdMs());
        }
        switch (config.dialect()) {
            case MYSQL -> {
                hc.addDataSourceProperty("sslMode", config.sslMode().isBlank()
                        ? config.useSsl() ? "REQUIRED" : "DISABLED" : config.sslMode());
                hc.addDataSourceProperty("allowPublicKeyRetrieval", config.allowPublicKeyRetrieval());
                hc.addDataSourceProperty("cachePrepStmts", true);
                hc.addDataSourceProperty("prepStmtCacheSize", 256);
                hc.addDataSourceProperty("prepStmtCacheSqlLimit", 4096);
                hc.addDataSourceProperty("useServerPrepStmts", true);
                hc.addDataSourceProperty("useCursorFetch", true);
                hc.addDataSourceProperty("rewriteBatchedStatements", true);
                hc.addDataSourceProperty("cacheResultSetMetadata", true);
                hc.addDataSourceProperty("elideSetAutoCommits", true);
                hc.addDataSourceProperty("maintainTimeStats", false);
                hc.addDataSourceProperty("useLocalSessionState", true);
                hc.addDataSourceProperty("characterEncoding", "UTF-8");
            }
            case MARIADB -> {
                hc.addDataSourceProperty("sslMode", config.sslMode().isBlank()
                        ? config.useSsl() ? "verify-full" : "disable" : config.sslMode());
                hc.addDataSourceProperty("useBulkStmts", true);
                hc.addDataSourceProperty("useBulkStmtsForInserts", true);
                hc.addDataSourceProperty("cachePrepStmts", true);
                hc.addDataSourceProperty("prepStmtCacheSize", 256);
                hc.addDataSourceProperty("prepStmtCacheSqlLimit", 4096);
            }
            case POSTGRESQL -> {
                hc.addDataSourceProperty("sslmode", config.sslMode().isBlank()
                        ? config.useSsl() ? "verify-full" : "disable" : config.sslMode());
                hc.addDataSourceProperty("reWriteBatchedInserts", true);
                hc.addDataSourceProperty("prepareThreshold", 3);
                hc.addDataSourceProperty("tcpKeepAlive", true);
                hc.addDataSourceProperty("binaryTransfer", true);
            }
            case SQLITE -> throw new IllegalArgumentException("SQLite does not use HikariCP");
        }
        for (var entry : config.jdbcParams().entrySet()) {
            hc.addDataSourceProperty(entry.getKey(), entry.getValue());
        }
        HikariDataSource ds = new HikariDataSource(hc);
        return new PoolHandle() {
            @Override
            public DataSource dataSource() {
                return ds;
            }

            @Override
            public Connection getConnection() throws SQLException {
                return ds.getConnection();
            }

            @Override
            public boolean isClosed() {
                return ds.isClosed();
            }

            @Override
            public void close() {
                ds.close();
            }
        };
    }
}
