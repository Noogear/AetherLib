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
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private final AtomicInteger readerCursor = new AtomicInteger();
    private final Map<TableMeta<?, ?>, TableRepo<?, ?>> repos = new ConcurrentHashMap<>();
    private final AtomicLong schemaVersion = new AtomicLong();
    private final LinkedBlockingQueue<GroupedItem> groupedQueue = new LinkedBlockingQueue<>();
    private final AtomicBoolean groupedScheduled = new AtomicBoolean();
    private final AtomicBoolean acceptingGrouped = new AtomicBoolean();

    private sealed interface GroupedItem permits GroupedWrite, GroupedFlush {}
    private record GroupedWrite<T>(SqlWriteWork<T> work, CompletableFuture<T> future) implements GroupedItem {}
    private record GroupedFlush(CompletableFuture<Void> done) implements GroupedItem {}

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
            acceptingGrouped.set(dialect == SqlDialect.SQLITE);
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
                int count = Math.max(1, Math.min(8, Integer.getInteger("aether.db.sqlite.readers", 2)));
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
        Connection connection;
        if (readOnly) {
            connection = DriverManager.getConnection(url);
        } else {
            // Use BEGIN IMMEDIATE on write transactions to prevent deferred read->write upgrade SQLITE_BUSY storms.
            Properties props = new Properties();
            props.setProperty("transaction_mode", "IMMEDIATE");
            connection = DriverManager.getConnection(url, props);
        }
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=" + config.sqliteBusyTimeoutMs());
            statement.execute("PRAGMA foreign_keys=" + (config.sqliteForeignKeys() ? "ON" : "OFF"));
            MemoryProfile profile = MemoryProfile.fromProperty();
            int writerCacheKb = Math.max(2048, Integer.getInteger("aether.db.sqlite.writerCacheKb", profile.writerCacheKb()));
            int readerCacheKb = Math.max(1024, Integer.getInteger("aether.db.sqlite.readerCacheKb", profile.readerCacheKb()));
            long mmapBytes = Math.max(0L, Long.getLong("aether.db.sqlite.mmapBytes", profile.mmapBytes()));
            statement.execute("PRAGMA cache_size=" + -(readOnly ? readerCacheKb : writerCacheKb));
            statement.execute("PRAGMA temp_store=MEMORY");
            statement.execute("PRAGMA mmap_size=" + mmapBytes);
            if (readOnly) {
                statement.execute("PRAGMA query_only=ON");
            } else {
                statement.execute("PRAGMA synchronous=NORMAL");
                statement.execute("PRAGMA wal_autocheckpoint=" + config.sqliteWalAutocheckpoint());
                statement.execute("PRAGMA journal_size_limit=67108864");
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
        int start = (readerCursor.getAndIncrement() & 0x7FFF_FFFF) % size;
        for (;;) {
            for (int i = 0; i < size; i++) {
                SqlSession candidate = readers.get((start + i) % size);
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
            SqlSession internal = (SqlSession) session;
            Connection connection = session.rawConnection();
            boolean localSqliteWriter = pool == null && internal == writer;
            boolean alreadyInTx = localSqliteWriter ? internal.isSqliteInTransaction() : !connection.getAutoCommit();
            if (alreadyInTx) {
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
                if (localSqliteWriter) {
                    internal.setSqliteInTransaction(true);
                }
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
                                internal.invalidateStatements();
                            } catch (SQLException cacheFailure) {
                                failure.addSuppressed(cacheFailure);
                            }
                        }
                    }
                    throw failure;
                } finally {
                    if (localSqliteWriter) {
                        internal.setSqliteInTransaction(false);
                    }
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

    /**
     * Cross-call Group Commit write: on SQLite, coalesces concurrent independent writes arriving within
     * {@link DatabaseConfig#sqliteGroupCommitMs()} (up to {@link DatabaseConfig#sqliteGroupCommitMaxBatch()})
     * into a single {@code BEGIN IMMEDIATE ... COMMIT} transaction on {@code writeExecutor} (zero extra threads).
     * If any single operation throws, the group rolls back and replays individually so healthy callers still commit.
     * On MySQL / MariaDB / PostgreSQL, delegates directly to {@link #transactionAsync(SqlWriteWork)}.
     */
    public <T> CompletableFuture<T> writeGroupedAsync(SqlWriteWork<T> work) {
        Objects.requireNonNull(work, "work");
        if (dialect != SqlDialect.SQLITE) {
            return transactionAsync(work);
        }
        if (!acceptingGrouped.get()) {
            return CompletableFuture.failedFuture(new SQLException("Database executor is closed"));
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        groupedQueue.offer(new GroupedWrite<>(work, future));
        scheduleGroupedDrain();
        return future;
    }

    /** Fire-and-forget / void variant of {@link #writeGroupedAsync(SqlWriteWork)}. */
    public CompletableFuture<Void> writeGroupedVoidAsync(SqlWriteConsumer work) {
        Objects.requireNonNull(work, "work");
        return writeGroupedAsync(session -> {
            work.accept(session);
            return null;
        });
    }

    /** Wakes any active SQLite group-commit window immediately and completes once all prior grouped writes commit. */
    public CompletableFuture<Void> flushGroupedAsync() {
        if (dialect != SqlDialect.SQLITE) {
            return CompletableFuture.completedFuture(null);
        }
        if (groupedQueue.isEmpty() && !groupedScheduled.get()) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> done = new CompletableFuture<>();
        groupedQueue.offer(new GroupedFlush(done));
        scheduleGroupedDrain();
        return done;
    }

    private void scheduleGroupedDrain() {
        ExecutorService exec = writeExecutor;
        if (exec == null) {
            failRemainingGrouped(new SQLException("Database executor is closed"));
            return;
        }
        if (groupedScheduled.compareAndSet(false, true)) {
            try {
                exec.execute(this::drainGroupedWrites);
            } catch (RejectedExecutionException ex) {
                groupedScheduled.set(false);
                failRemainingGrouped(ex);
            }
        }
    }

    private void drainGroupedWrites() {
        int maxBatch = config.sqliteGroupCommitMaxBatch();
        long windowNanos = TimeUnit.MILLISECONDS.toNanos(config.sqliteGroupCommitMs());
        List<GroupedWrite<?>> ops = new ArrayList<>(Math.min(maxBatch, 64));
        List<GroupedFlush> flushes = null;
        try {
            GroupedItem first = groupedQueue.poll();
            if (first == null) {
                return;
            }
            boolean flushNow = false;
            if (first instanceof GroupedWrite<?> gw) {
                ops.add(gw);
            } else if (first instanceof GroupedFlush gf) {
                flushes = new ArrayList<>(2);
                flushes.add(gf);
                flushNow = true;
            }
            if (!flushNow && acceptingGrouped.get() && ops.size() < maxBatch) {
                long deadline = System.nanoTime() + windowNanos;
                while (ops.size() < maxBatch && acceptingGrouped.get()) {
                    long rem = deadline - System.nanoTime();
                    if (rem <= 0L) break;
                    GroupedItem next;
                    try {
                        next = groupedQueue.poll(rem, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    if (next == null) break;
                    if (next instanceof GroupedWrite<?> gw) {
                        ops.add(gw);
                    } else if (next instanceof GroupedFlush gf) {
                        if (flushes == null) flushes = new ArrayList<>(2);
                        flushes.add(gf);
                        break;
                    }
                }
            } else {
                while (ops.size() < maxBatch) {
                    GroupedItem next = groupedQueue.poll();
                    if (next == null) break;
                    if (next instanceof GroupedWrite<?> gw) {
                        ops.add(gw);
                    } else if (next instanceof GroupedFlush gf) {
                        if (flushes == null) flushes = new ArrayList<>(2);
                        flushes.add(gf);
                    }
                }
            }
            executeGroupedBatch(ops);
            if (flushes != null) {
                for (GroupedFlush gf : flushes) {
                    gf.done().complete(null);
                }
            }
        } finally {
            groupedScheduled.set(false);
            if (!groupedQueue.isEmpty() && writeExecutor != null && !writeExecutor.isShutdown()) {
                scheduleGroupedDrain();
            }
        }
    }

    private void executeGroupedBatch(List<GroupedWrite<?>> ops) {
        int count = ops.size();
        if (count == 0) {
            return;
        }
        Object[] results = new Object[count];
        try {
            transaction(session -> {
                for (int i = 0; i < count; i++) {
                    results[i] = ops.get(i).work().apply(session);
                }
                return null;
            });
            for (int i = 0; i < count; i++) {
                completeGrouped(ops.get(i).future(), results[i]);
            }
        } catch (Throwable batchFailure) {
            if (count == 1) {
                ops.getFirst().future().completeExceptionally(batchFailure);
                return;
            }
            // Isolate faulty writes by replaying each op in its own transaction after group rollback.
            for (GroupedWrite<?> op : ops) {
                try {
                    Object res = transaction(op.work());
                    completeGrouped(op.future(), res);
                } catch (Throwable singleFailure) {
                    op.future().completeExceptionally(singleFailure);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> void completeGrouped(CompletableFuture<T> future, Object value) {
        future.complete((T) value);
    }

    private void failRemainingGrouped(Throwable cause) {
        GroupedItem item;
        while ((item = groupedQueue.poll()) != null) {
            if (item instanceof GroupedWrite<?> gw) {
                gw.future().completeExceptionally(cause);
            } else if (item instanceof GroupedFlush gf) {
                gf.done().complete(null);
            }
        }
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

    private static void awaitExecutorShutdown(ExecutorService executor, long timeoutMillis) {
        try {
            if (!executor.awaitTermination(timeoutMillis, TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(2_000L, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void close() {
        if (scope.isBound()) {
            throw new IllegalStateException("Cannot close the database inside a SQL scope");
        }
        acceptingGrouped.set(false);
        if (dialect == SqlDialect.SQLITE && writeExecutor != null) {
            CompletableFuture<Void> drainFlush = new CompletableFuture<>();
            groupedQueue.offer(new GroupedFlush(drainFlush));
            scheduleGroupedDrain();
            try {
                drainFlush.get(10, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                if (Thread.currentThread().isInterrupted()) {
                    Thread.currentThread().interrupt();
                }
            }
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
            awaitExecutorShutdown(reads, 10_000L);
        }
        if (writes != null) {
            awaitExecutorShutdown(writes, 10_000L);
        }
        if (!groupedQueue.isEmpty() && writer != null) {
            // Flush any straggler enqueued right as acceptingGrouped flipped false.
            List<GroupedWrite<?>> stragglers = new ArrayList<>();
            List<GroupedFlush> flushes = new ArrayList<>();
            GroupedItem item;
            while ((item = groupedQueue.poll()) != null) {
                if (item instanceof GroupedWrite<?> gw) stragglers.add(gw);
                else if (item instanceof GroupedFlush gf) flushes.add(gf);
            }
            executeGroupedBatch(stragglers);
            for (GroupedFlush gf : flushes) gf.done().complete(null);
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
