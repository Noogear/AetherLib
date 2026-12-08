package com.aether.database;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

public final class AetherDatabase implements AutoCloseable {

    public static Builder builder(Path dataDirectory, DatabaseConfig config) {
        return new Builder(dataDirectory, config);
    }

    public static final class Builder {
        private final Path directory;
        private final DatabaseConfig config;
        private final Map<Class<?>, SqlCodec<?>> codecs = new HashMap<>();
        private String poolName = "AetherDB";

        private Builder(Path directory, DatabaseConfig config) {
            this.directory = directory;
            this.config = config;
        }

        public Builder poolName(String name) {
            poolName = Objects.requireNonNull(name);
            return this;
        }

        public <T> Builder codec(Class<T> type, SqlCodec<T> codec) {
            codecs.put(type, codec);
            return this;
        }

        public AetherDatabase build() {
            return new AetherDatabase(directory, config, poolName, codecs);
        }
    }

    private static final int CLOSING_BIT = Integer.MIN_VALUE;

    private final Path directory;
    private final DatabaseConfig config;
    private final SqlDialect dialect;
    private final String prefix;
    private final String poolName;
    private final SqlCodecRegistry codecs;
    private final AtomicInteger activeOps = new AtomicInteger(CLOSING_BIT);
    private final Object closeMonitor = new Object();
    private final ReentrantLock writerLock = new ReentrantLock(false);
    private final ScopedValue<Scope> scope = ScopedValue.newInstance();
    private final List<SqlSession> readers = new ArrayList<>();
    private final Map<TableMeta<?, ?>, TableRepo<?, ?>> repos = new ConcurrentHashMap<>();
    private final AtomicLong schemaVersion = new AtomicLong();

    private volatile boolean initialized;
    private volatile boolean mysqlRowAlias;
    private volatile ExecutorService readExecutor;
    private volatile ExecutorService writeExecutor;
    private SqlSession writer;
    private Semaphore sqliteReaderPermits;
    private Semaphore readPermits;
    private Semaphore writePermits;
    private HikariPoolSupport.PoolHandle pool;

    public AetherDatabase(Path directory, DatabaseConfig config, String poolName) {
        this(directory, config, poolName, Map.of());
    }

    private AetherDatabase(Path directory, DatabaseConfig config, String poolName, Map<Class<?>, SqlCodec<?>> codecs) {
        this.directory = Objects.requireNonNull(directory);
        this.config = Objects.requireNonNull(config);
        this.poolName = poolName == null || poolName.isBlank() ? "AetherDB" : poolName;
        this.dialect = config.dialect();
        this.mysqlRowAlias = this.dialect == SqlDialect.MYSQL;
        this.prefix = config.sanitizedTablePrefix();
        this.codecs = new SqlCodecRegistry(dialect, config.uuidMode(), codecs);
    }

    long schemaVersion() { return schemaVersion.get(); }
    void schemaChanged() { schemaVersion.incrementAndGet(); }
    boolean useMysqlRowAlias() { return mysqlRowAlias; }

    int sqliteReaderCount() { return readers.size(); }

    static int remoteWriteReserve(int maxPool) {
        if (maxPool <= 1) {
            return 0;
        }
        return maxPool == 2 ? 1 : Math.max(1, maxPool / 4);
    }

    static int remoteReadPermitCount(int maxPool) {
        return Math.max(1, maxPool - remoteWriteReserve(maxPool));
    }

    long statementCacheHits() {
        long total = writer != null && writer.statementCache() != null ? writer.statementCache().hits() : 0L;
        for (SqlSession reader : readers) {
            if (reader.statementCache() != null) {
                total += reader.statementCache().hits();
            }
        }
        return total;
    }

    long statementCacheMisses() {
        long total = writer != null && writer.statementCache() != null ? writer.statementCache().misses() : 0L;
        for (SqlSession reader : readers) {
            if (reader.statementCache() != null) {
                total += reader.statementCache().misses();
            }
        }
        return total;
    }

    public DatabaseConfig config() { return config; }
    public SqlDialect dialect() { return dialect; }
    public UuidStorageMode uuidMode() { return config.uuidMode(); }
    public String tablePrefix() { return prefix; }
    public String table(String logicalName) { return prefix + logicalName; }
    public SqlCodecRegistry codecs() { return codecs; }
    public boolean isInitialized() { return initialized; }

    public DataSource dataSource() {
        var handle = pool;
        return handle == null ? null : handle.dataSource();
    }

    public synchronized void initialize() throws SQLException {
        if (initialized) {
            return;
        }
        try {
            if (dialect == SqlDialect.SQLITE) {
                initializeSqlite();
            } else {
                pool = HikariPoolSupport.open(config, poolName);
                if (dialect == SqlDialect.MYSQL) {
                    boolean detected;
                    try (Connection conn = pool.getConnection()) {
                        var meta = conn.getMetaData();
                        detected = SqlDialect.supportsMysqlRowAlias(
                                meta.getDatabaseMajorVersion(),
                                meta.getDatabaseMinorVersion(),
                                meta.getDatabaseProductVersion());
                    }
                    if (detected != mysqlRowAlias) {
                        mysqlRowAlias = detected;
                        repos.values().forEach(TableRepo::refreshDialectSql);
                    }
                }
                int maxPool = config.effectivePoolSize();
                readPermits = new Semaphore(remoteReadPermitCount(maxPool));
                writePermits = new Semaphore(maxPool);
                ExecutorService virtualExecutor = Executors.newThreadPerTaskExecutor(
                        Thread.ofVirtual().name(poolName + "-vt-", 1).factory());
                readExecutor = virtualExecutor;
                writeExecutor = virtualExecutor;
            }
            initialized = true;
            activeOps.set(0);
        } catch (IOException ex) {
            throw new SQLException("Failed to create SQLite directory", ex);
        } catch (NoClassDefFoundError err) {
            throw new SQLException("HikariCP is required for " + dialect + " connections", err);
        }
    }

    private void initializeSqlite() throws IOException, SQLException {
        boolean memory = config.file().equals(":memory:");
        Path file = memory ? null : config.resolvedSqlitePath(directory).toAbsolutePath();
        if (file != null) {
            Files.createDirectories(file.getParent());
        }
        String url = "jdbc:sqlite:" + (memory ? ":memory:" : file);
        try {
            writer = openSqlite(url, false);
            boolean wal;
            try (var statement = writer.rawConnection().createStatement();
                 var mode = statement.executeQuery("PRAGMA journal_mode=" + config.sqliteJournalMode())) {
                wal = mode.next() && "wal".equalsIgnoreCase(mode.getString(1));
            }
            writeExecutor = Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name(poolName + "-write").factory());
            if (wal && !memory) {
                int count = 4;
                for (int i = 0; i < count; i++) {
                    readers.add(openSqlite(url, true));
                }
                sqliteReaderPermits = new Semaphore(count);
                AtomicInteger nextReader = new AtomicInteger();
                readExecutor = Executors.newFixedThreadPool(count, task -> {
                    int idx = nextReader.getAndIncrement();
                    SqlSession assigned = readers.get(idx % count);
                    return new ReaderThread(this, assigned, task, poolName + "-read-" + (idx + 1));
                });
            } else {
                readExecutor = writeExecutor;
            }
        } catch (SQLException | RuntimeException ex) {
            close();
            throw ex;
        }
    }

    private SqlSession openSqlite(String url, boolean readOnly) throws SQLException {
        Connection connection = DriverManager.getConnection(url);
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=" + config.sqliteBusyTimeoutMs());
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA cache_size=" + (readOnly ? -32768 : -65536));
            statement.execute("PRAGMA temp_store=MEMORY");
            statement.execute("PRAGMA mmap_size=268435456");
            if (readOnly) {
                statement.execute("PRAGMA query_only=ON");
            } else {
                statement.execute("PRAGMA synchronous=NORMAL");
                statement.execute("PRAGMA wal_autocheckpoint=1000");
            }
            return new SqlSession(this, connection, new PreparedStatementCache(connection), readOnly);
        } catch (SQLException ex) {
            try {
                connection.close();
            } catch (SQLException failure) {
                ex.addSuppressed(failure);
            }
            throw ex;
        }
    }

    @SuppressWarnings("unchecked")
    public <R extends Record, ID> TableRepo<R, ID> repo(TableMeta<R, ID> table) {
        return (TableRepo<R, ID>) repos.computeIfAbsent(table, ignored -> new TableRepo<>(this, table));
    }

    public <T> T read(SqlReadWork<T> work) throws SQLException {
        return use(false, work::apply);
    }

    public <T> T write(SqlWriteWork<T> work) throws SQLException {
        return use(true, work);
    }

    public void writeVoid(SqlWriteConsumer work) throws SQLException {
        write(session -> {
            work.accept(session);
            return null;
        });
    }

    private boolean enterOp() {
        for (;;) {
            int s = activeOps.get();
            if (s < 0) return false;
            if (activeOps.compareAndSet(s, s + 1)) return true;
        }
    }

    private void exitOp() {
        if (activeOps.decrementAndGet() == CLOSING_BIT) {
            synchronized (closeMonitor) {
                closeMonitor.notifyAll();
            }
        }
    }

    private <T> T use(boolean write, SqlWriteWork<T> work) throws SQLException {
        if (scope.isBound()) {
            Scope enclosing = scope.get();
            if (write && !enclosing.write()) {
                throw new SQLException("A read scope cannot acquire a write connection");
            }
            return work.apply(enclosing.session());
        }
        if (!enterOp()) {
            throw new SQLException("AetherDatabase is closed or has not been initialized");
        }
        try {
            if (pool != null) {
                Semaphore permits = write ? writePermits : readPermits;
                acquirePermit(permits, write ? "write connection" : "read connection");
                try (Connection connection = pool.getConnection()) {
                    return scoped(write, new SqlSession(this, connection, null, false), work);
                } finally {
                    permits.release();
                }
            }
            if (!write && sqliteReaderPermits != null) {
                acquirePermit(sqliteReaderPermits, "SQLite reader");
                SqlSession reader = null;
                try {
                    if (Thread.currentThread() instanceof ReaderThread rt
                            && rt.owner == this
                            && rt.preferredReader.tryAcquireLease()) {
                        reader = rt.preferredReader;
                    } else {
                        reader = claimAnyIdleReader();
                    }
                    return scoped(false, reader, work);
                } finally {
                    if (reader != null) {
                        reader.releaseLease();
                    }
                    sqliteReaderPermits.release();
                }
            }
            writerLock.lock();
            try {
                return scoped(write, writer, work);
            } finally {
                writerLock.unlock();
            }
        } finally {
            exitOp();
        }
    }

    private void acquirePermit(Semaphore permits, String resource) throws SQLException {
        try {
            if (!permits.tryAcquire(config.connectionTimeoutMs(), TimeUnit.MILLISECONDS)) {
                throw new SQLException("Timed out waiting for " + resource);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while waiting for " + resource, ex);
        }
    }

    private SqlSession claimAnyIdleReader() {
        int size = readers.size();
        for (;;) {
            for (int i = 0; i < size; i++) {
                SqlSession candidate = readers.get(i);
                if (candidate.tryAcquireLease()) {
                    return candidate;
                }
            }
            Thread.onSpinWait();
        }
    }

    private <T> T scoped(boolean write, SqlSession session, SqlWriteWork<T> work) throws SQLException {
        return ScopedValue.where(scope, new Scope(write, session))
                .call(() -> work.apply(session));
    }

    private record Scope(boolean write, SqlSession session) {}

    private static final class ReaderThread extends Thread {
        final AetherDatabase owner;
        final SqlSession preferredReader;

        ReaderThread(AetherDatabase owner, SqlSession preferredReader, Runnable task, String name) {
            super(task, name);
            this.owner = owner;
            this.preferredReader = preferredReader;
            setDaemon(true);
        }
    }

    public <T> T transaction(SqlWriteWork<T> work) throws SQLException {
        return transaction(null, work);
    }

    public <T> T transaction(IsolationLevel isolation, SqlWriteWork<T> work) throws SQLException {
        return write(session -> {
            Connection connection = session.rawConnection();
            if (!connection.getAutoCommit()) {
                if (isolation != null) {
                    throw new SQLException("Cannot change isolation inside a transaction");
                }
                var savepoint = connection.setSavepoint();
                try {
                    T result = work.apply(session);
                    connection.releaseSavepoint(savepoint);
                    return result;
                } catch (SQLException | RuntimeException | Error failure) {
                    try {
                        connection.rollback(savepoint);
                        connection.releaseSavepoint(savepoint);
                    } catch (SQLException rollbackFailure) {
                        failure.addSuppressed(rollbackFailure);
                    }
                    throw failure;
                }
            }
            int previous = isolation == null ? 0 : connection.getTransactionIsolation();
            if (isolation != null) {
                connection.setTransactionIsolation(isolation.jdbcLevel);
            }
            try {
                connection.setAutoCommit(false);
                try {
                    T result = work.apply(session);
                    connection.commit();
                    return result;
                } catch (SQLException | RuntimeException | Error failure) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        failure.addSuppressed(rollbackFailure);
                        if (pool != null) {
                            try {
                                connection.close();
                            } catch (SQLException closeFailure) {
                                failure.addSuppressed(closeFailure);
                            }
                        } else {
                            try {
                                ((SqlSession) session).invalidateStatements();
                            } catch (SQLException cacheFailure) {
                                failure.addSuppressed(cacheFailure);
                            }
                        }
                    }
                    throw failure;
                } finally {
                    if (!connection.isClosed()) {
                        connection.setAutoCommit(true);
                    }
                }
            } finally {
                if (isolation != null && !connection.isClosed()) {
                    connection.setTransactionIsolation(previous);
                }
            }
        });
    }

    public <T> CompletableFuture<T> readAsync(SqlReadWork<T> work) {
        return submit(readExecutor, () -> read(work));
    }

    public <T> CompletableFuture<T> writeAsync(SqlWriteWork<T> work) {
        return submit(writeExecutor, () -> write(work));
    }

    public CompletableFuture<Void> writeVoidAsync(SqlWriteConsumer work) {
        return writeAsync(session -> {
            work.accept(session);
            return null;
        });
    }

    public <T> CompletableFuture<T> transactionAsync(SqlWriteWork<T> work) {
        return transactionAsync(null, work);
    }

    public <T> CompletableFuture<T> transactionAsync(IsolationLevel isolation, SqlWriteWork<T> work) {
        return submit(writeExecutor, () -> transaction(isolation, work));
    }

    private static <T> CompletableFuture<T> submit(Executor executor, Callable<T> job) {
        if (executor == null) {
            return CompletableFuture.failedFuture(new SQLException("Database executor is closed"));
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return job.call();
                } catch (Exception ex) {
                    throw new CompletionException(ex);
                }
            }, executor);
        } catch (RejectedExecutionException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    @Override
    public synchronized void close() {
        if (scope.isBound()) {
            throw new IllegalStateException("Cannot close the database inside a SQL scope");
        }
        ExecutorService writes = writeExecutor;
        ExecutorService reads = readExecutor;
        writeExecutor = null;
        readExecutor = null;
        if (writes != null) {
            writes.shutdown();
        }
        if (reads != null && reads != writes) {
            reads.shutdown();
        }
        if (reads != null && reads != writes) {
            reads.close();
        }
        if (writes != null) {
            writes.close();
        }
        initialized = false;
        if ((activeOps.getAndUpdate(s -> s | CLOSING_BIT) & ~CLOSING_BIT) != 0) {
            synchronized (closeMonitor) {
                boolean interrupted = false;
                while ((activeOps.get() & ~CLOSING_BIT) != 0) {
                    try {
                        closeMonitor.wait(50L);
                    } catch (InterruptedException ex) {
                        interrupted = true;
                    }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        for (SqlSession reader : readers) {
            closeSqlite(reader);
        }
        readers.clear();
        sqliteReaderPermits = null;
        readPermits = null;
        writePermits = null;
        if (writer != null) {
            try (var statement = writer.rawConnection().createStatement()) {
                statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
                statement.execute("PRAGMA optimize");
            } catch (SQLException ex) {
                logShutdownFailure(ex);
            }
            closeSqlite(writer);
            writer = null;
        }
        if (pool != null) {
            pool.close();
            pool = null;
        }
    }

    private static void closeSqlite(SqlSession session) {
        try (Connection connection = session.rawConnection()) {
            session.invalidateStatements();
        } catch (SQLException ex) {
            logShutdownFailure(ex);
        }
    }

    private static void logShutdownFailure(SQLException ex) {
        System.getLogger(AetherDatabase.class.getName()).log(System.Logger.Level.WARNING,
                "Failed to finalize SQLite connection", ex);
    }
}
