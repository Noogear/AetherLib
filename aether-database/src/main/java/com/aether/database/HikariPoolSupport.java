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

    static PoolHandle open(DatabaseConfig config, String poolName, String jdbcUrl) {
        HikariConfig hc = new HikariConfig();
        hc.setPoolName(poolName);
        hc.setJdbcUrl(jdbcUrl);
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
        if (config.sslMode() != null && !config.sslMode().isBlank()) {
            String propName = config.databaseType() == DatabaseType.POSTGRESQL ? "sslmode" : "sslMode";
            hc.addDataSourceProperty(propName, config.sslMode());
        }
        DatabaseType dbType = config.databaseType();
        if (dbType == DatabaseType.MYSQL || dbType == DatabaseType.MARIADB) {
            hc.addDataSourceProperty("cachePrepStmts", "true");
            hc.addDataSourceProperty("prepStmtCacheSize", "250");
            hc.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
            hc.addDataSourceProperty("useServerPrepStmts", "true");
            hc.addDataSourceProperty("rewriteBatchedStatements", "true");
            hc.addDataSourceProperty("cacheResultSetMetadata", "true");
            hc.addDataSourceProperty("elideSetAutoCommits", "true");
            hc.addDataSourceProperty("maintainTimeStats", "false");
        } else if (dbType == DatabaseType.POSTGRESQL) {
            hc.addDataSourceProperty("reWriteBatchedInserts", "true");
            hc.addDataSourceProperty("prepareThreshold", "3");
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
