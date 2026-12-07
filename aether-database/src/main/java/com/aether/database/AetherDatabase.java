package com.aether.database;

import org.jetbrains.annotations.Nullable;

import javax.sql.DataSource;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Unified SQL persistence engine supporting SQLite (WAL mode with synchronized single connection)
 * and MySQL/MariaDB/PostgreSQL (lazy HikariCP connection pool), with sync &amp; async transaction helpers.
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
    private final DatabaseType databaseType;
    private final SqlDialect dialect;
    private final String sanitizedPrefix;
    private final String poolName;
    private final Object sqliteLock = new Object();

    private volatile boolean initialized;
    private @Nullable Connection sqliteConnection;
    private @Nullable ExecutorService sqliteExecutor;
    private @Nullable HikariPoolSupport.PoolHandle poolHandle;

    public AetherDatabase(Path dataDirectory, DatabaseConfig config, String poolName) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.config = Objects.requireNonNull(config, "config");
        this.databaseType = config.databaseType();
        this.dialect = SqlDialect.from(this.databaseType);
        this.sanitizedPrefix = config.sanitizedTablePrefix();
        this.poolName = (poolName == null || poolName.isBlank()) ? "AetherDB" : poolName;
    }

    public DatabaseConfig config() {
        return config;
    }

    public SqlDialect dialect() {
        return dialect;
    }

    public String tablePrefix() {
        return sanitizedPrefix;
    }

    public String table(String baseName) {
        return sanitizedPrefix + baseName;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public @Nullable DataSource dataSource() {
        HikariPoolSupport.PoolHandle handle = this.poolHandle;
        return handle != null ? handle.dataSource() : null;
    }

    /**
     * Borrows a JDBC connection compatible with {@code try-with-resources}. For SQLite, returns a
     * non-closing proxy over the shared WAL connection so closing the handle never shuts down the DB.
     */
    public Connection borrowConnection() throws SQLException {
        ensureInitialized();
        if (databaseType == DatabaseType.SQLITE) {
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
        HikariPoolSupport.PoolHandle pool = this.poolHandle;
        if (pool == null || pool.isClosed()) {
            throw new SQLException("Connection pool is closed");
        }
        return pool.getConnection();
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

        if (databaseType == DatabaseType.SQLITE) {
            Path dbPath = config.resolvedSqlitePath(dataDirectory);
            if (dbPath.getParent() != null) {
                try {
                    Files.createDirectories(dbPath.getParent());
                } catch (IOException ex) {
                    throw new SQLException("Failed to create SQLite parent directory", ex);
                }
            }
            Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=" + config.sqliteJournalMode());
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA foreign_keys=ON");
                st.execute("PRAGMA busy_timeout=" + config.sqliteBusyTimeoutMs());
                executeOptionalPragma(st, "PRAGMA cache_size=-32000");
                executeOptionalPragma(st, "PRAGMA temp_store=MEMORY");
                executeOptionalPragma(st, "PRAGMA mmap_size=134217728");
            }
            this.sqliteConnection = conn;
            if (this.sqliteExecutor == null || this.sqliteExecutor.isShutdown()) {
                this.sqliteExecutor = Executors.newSingleThreadExecutor(
                        Thread.ofPlatform().daemon(true).name(poolName + "-sqlite-", 1).factory());
            }
        } else {
            try {
                this.poolHandle = HikariPoolSupport.open(config, poolName, buildJdbcUrl(config));
            } catch (NoClassDefFoundError err) {
                throw new SQLException(
                        "HikariCP is required for " + databaseType
                                + " connections. Include com.zaxxer:HikariCP in your plugin dependencies or loader.",
                        err
                );
            }
        }
        this.initialized = true;
    }

    private static void executeOptionalPragma(Statement st, String sql) {
        try {
            st.execute(sql);
        } catch (SQLException ignored) {
        }
    }

    public <T> T withConnection(SqlFunction<T> work) throws SQLException {
        ensureInitialized();
        if (databaseType == DatabaseType.SQLITE) {
            synchronized (sqliteLock) {
                if (sqliteConnection == null || sqliteConnection.isClosed()) {
                    throw new SQLException("SQLite connection is closed");
                }
                return work.apply(sqliteConnection);
            }
        }
        HikariPoolSupport.PoolHandle pool = this.poolHandle;
        if (pool == null || pool.isClosed()) {
            throw new SQLException("Connection pool is closed");
        }
        try (Connection conn = pool.getConnection()) {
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

    private Executor effectiveExecutor(Executor callerExecutor) {
        if (databaseType == DatabaseType.SQLITE) {
            ExecutorService dedicated = this.sqliteExecutor;
            if (dedicated != null && !dedicated.isShutdown()) {
                return dedicated;
            }
        }
        return callerExecutor;
    }

    public <T> CompletableFuture<T> queryAsync(Executor executor, SqlFunction<T> work) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return withConnection(work);
            } catch (SQLException ex) {
                throw new CompletionException(ex);
            }
        }, effectiveExecutor(executor));
    }

    public CompletableFuture<Void> executeAsync(Executor executor, SqlConsumer work) {
        return CompletableFuture.runAsync(() -> {
            try {
                execute(work);
            } catch (SQLException ex) {
                throw new CompletionException(ex);
            }
        }, effectiveExecutor(executor));
    }

    public CompletableFuture<Void> transactionAsync(Executor executor, SqlConsumer work) {
        return CompletableFuture.runAsync(() -> {
            try {
                executeTransaction(work);
            } catch (SQLException ex) {
                throw new CompletionException(ex);
            }
        }, effectiveExecutor(executor));
    }

    @Override
    public synchronized void close() {
        initialized = false;
        ExecutorService dedicated = this.sqliteExecutor;
        this.sqliteExecutor = null;
        if (dedicated != null) {
            dedicated.shutdown();
            try {
                if (!dedicated.awaitTermination(3000L, TimeUnit.MILLISECONDS)) {
                    dedicated.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                dedicated.shutdownNow();
            }
        }
        synchronized (sqliteLock) {
            if (sqliteConnection != null) {
                try {
                    sqliteConnection.close();
                } catch (SQLException ignored) {
                }
                sqliteConnection = null;
            }
        }
        if (poolHandle != null) {
            poolHandle.close();
            poolHandle = null;
        }
    }

    private void ensureInitialized() throws SQLException {
        if (!initialized) {
            throw new SQLException("AetherDatabase has not been initialized");
        }
    }

    private static String buildJdbcUrl(DatabaseConfig cfg) {
        String rawExtra = cfg.jdbcExtraParams();
        String extra = (rawExtra != null && !rawExtra.isBlank())
                ? (rawExtra.startsWith("?") ? rawExtra : "?" + rawExtra)
                : "";
        return switch (cfg.databaseType()) {
            case MYSQL -> "jdbc:mysql://" + cfg.host() + ":" + cfg.effectivePort() + "/" + cfg.database()
                    + (extra.isEmpty() ? "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8" : extra);
            case MARIADB -> "jdbc:mariadb://" + cfg.host() + ":" + cfg.effectivePort() + "/" + cfg.database() + extra;
            case POSTGRESQL -> "jdbc:postgresql://" + cfg.host() + ":" + cfg.effectivePort() + "/" + cfg.database() + extra;
            case SQLITE -> "jdbc:sqlite:" + cfg.file();
        };
    }
}
