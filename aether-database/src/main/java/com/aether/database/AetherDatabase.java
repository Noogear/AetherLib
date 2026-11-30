package com.aether.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

/**
 * Unified SQL persistence engine supporting SQLite (WAL mode with synchronized single connection)
 * and MySQL/MariaDB/PostgreSQL (HikariCP connection pool), with sync &amp; async transaction helpers.
 */
public final class AetherDatabase implements AutoCloseable {

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }

    @FunctionalInterface
    public interface SqlConsumer {
        void accept(Connection connection) throws SQLException;
    }

    private final Path dataDirectory;
    private final DatabaseConfig config;
    private final SqlDialect dialect;
    private final String poolName;
    private final Object sqliteLock = new Object();

    private volatile boolean initialized;
    private @Nullable Connection sqliteConnection;
    private @Nullable HikariDataSource hikariDataSource;

    public AetherDatabase(Path dataDirectory, DatabaseConfig config, String poolName) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.config = Objects.requireNonNull(config, "config");
        this.dialect = SqlDialect.from(config.type());
        this.poolName = (poolName == null || poolName.isBlank()) ? "AetherDB" : poolName;
    }

    public DatabaseConfig config() {
        return config;
    }

    public SqlDialect dialect() {
        return dialect;
    }

    public String tablePrefix() {
        return config.tablePrefix();
    }

    public String table(String baseName) {
        return config.tablePrefix() + baseName;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public @Nullable HikariDataSource hikariDataSource() {
        return hikariDataSource;
    }

    /**
     * Borrows a JDBC connection compatible with {@code try-with-resources}. For SQLite, returns a
     * non-closing proxy over the shared WAL connection so closing the handle never shuts down the DB.
     */
    public Connection borrowConnection() throws SQLException {
        ensureInitialized();
        if (config.type() == DatabaseType.SQLITE) {
            Connection conn = this.sqliteConnection;
            if (conn == null || conn.isClosed()) {
                throw new SQLException("SQLite connection is closed");
            }
            return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if ("close".equals(method.getName())) {
                            return null;
                        }
                        if ("isClosed".equals(method.getName())) {
                            return conn.isClosed();
                        }
                        synchronized (sqliteLock) {
                            try {
                                return method.invoke(conn, args);
                            } catch (java.lang.reflect.InvocationTargetException ite) {
                                throw ite.getTargetException();
                            }
                        }
                    }
            );
        }
        HikariDataSource ds = this.hikariDataSource;
        if (ds == null || ds.isClosed()) {
            throw new SQLException("HikariDataSource is closed");
        }
        return ds.getConnection();
    }

    public synchronized void initialize() throws SQLException {
        if (initialized) {
            return;
        }
        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException ex) {
            throw new SQLException("Failed to create data directory: " + dataDirectory, ex);
        }

        if (config.type() == DatabaseType.SQLITE) {
            Path dbPath = dataDirectory.resolve(config.file());
            if (dbPath.getParent() != null) {
                try {
                    Files.createDirectories(dbPath.getParent());
                } catch (IOException ex) {
                    throw new SQLException("Failed to create SQLite parent directory", ex);
                }
            }
            Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA foreign_keys=ON");
                st.execute("PRAGMA busy_timeout=5000");
            }
            this.sqliteConnection = conn;
        } else {
            HikariConfig hc = new HikariConfig();
            hc.setPoolName(poolName);
            hc.setJdbcUrl(buildJdbcUrl(config));
            hc.setUsername(config.username());
            hc.setPassword(config.password());
            hc.setMaximumPoolSize(config.maxPoolSize());
            hc.setConnectionTimeout(config.connectionTimeoutMs());
            hc.setLeakDetectionThreshold(30_000L);
            if (config.type() == DatabaseType.MYSQL || config.type() == DatabaseType.MARIADB) {
                hc.addDataSourceProperty("cachePrepStmts", "true");
                hc.addDataSourceProperty("prepStmtCacheSize", "250");
                hc.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
                hc.addDataSourceProperty("useServerPrepStmts", "true");
            }
            this.hikariDataSource = new HikariDataSource(hc);
        }
        this.initialized = true;
    }

    public <T> T withConnection(SqlFunction<T> work) throws SQLException {
        ensureInitialized();
        if (config.type() == DatabaseType.SQLITE) {
            synchronized (sqliteLock) {
                if (sqliteConnection == null || sqliteConnection.isClosed()) {
                    throw new SQLException("SQLite connection is closed");
                }
                return work.apply(sqliteConnection);
            }
        }
        HikariDataSource ds = this.hikariDataSource;
        if (ds == null || ds.isClosed()) {
            throw new SQLException("HikariDataSource is closed");
        }
        try (Connection conn = ds.getConnection()) {
            return work.apply(conn);
        }
    }

    public void execute(SqlConsumer work) throws SQLException {
        withConnection(conn -> {
            work.accept(conn);
            return null;
        });
    }

    public <T> T withTransaction(SqlFunction<T> work) throws SQLException {
        return withConnection(conn -> {
            boolean previousAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = work.apply(conn);
                conn.commit();
                return result;
            } catch (Throwable ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                if (ex instanceof SQLException sqlEx) {
                    throw sqlEx;
                }
                if (ex instanceof RuntimeException runEx) {
                    throw runEx;
                }
                if (ex instanceof Error err) {
                    throw err;
                }
                throw new SQLException("Transaction failed", ex);
            } finally {
                try {
                    conn.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                }
            }
        });
    }

    public void executeTransaction(SqlConsumer work) throws SQLException {
        withTransaction(conn -> {
            work.accept(conn);
            return null;
        });
    }

    public <T> CompletableFuture<T> queryAsync(Executor executor, SqlFunction<T> work) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return withConnection(work);
            } catch (SQLException ex) {
                throw new CompletionException(ex);
            }
        }, executor);
    }

    public CompletableFuture<Void> executeAsync(Executor executor, SqlConsumer work) {
        return CompletableFuture.runAsync(() -> {
            try {
                execute(work);
            } catch (SQLException ex) {
                throw new CompletionException(ex);
            }
        }, executor);
    }

    public CompletableFuture<Void> transactionAsync(Executor executor, SqlConsumer work) {
        return CompletableFuture.runAsync(() -> {
            try {
                executeTransaction(work);
            } catch (SQLException ex) {
                throw new CompletionException(ex);
            }
        }, executor);
    }

    @Override
    public synchronized void close() {
        initialized = false;
        synchronized (sqliteLock) {
            if (sqliteConnection != null) {
                try {
                    sqliteConnection.close();
                } catch (SQLException ignored) {
                }
                sqliteConnection = null;
            }
        }
        if (hikariDataSource != null) {
            hikariDataSource.close();
            hikariDataSource = null;
        }
    }

    private void ensureInitialized() throws SQLException {
        if (!initialized) {
            throw new SQLException("AetherDatabase has not been initialized");
        }
    }

    private static String buildJdbcUrl(DatabaseConfig cfg) {
        String extra = (cfg.extraParams() != null && !cfg.extraParams().isBlank())
                ? (cfg.extraParams().startsWith("?") ? cfg.extraParams() : "?" + cfg.extraParams())
                : "";
        return switch (cfg.type()) {
            case MYSQL -> "jdbc:mysql://" + cfg.host() + ":" + cfg.port() + "/" + cfg.database()
                    + (extra.isEmpty() ? "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8" : extra);
            case MARIADB -> "jdbc:mariadb://" + cfg.host() + ":" + cfg.port() + "/" + cfg.database() + extra;
            case POSTGRESQL -> "jdbc:postgresql://" + cfg.host() + ":" + cfg.port() + "/" + cfg.database() + extra;
            case SQLITE -> "jdbc:sqlite:" + cfg.file();
        };
    }
}
