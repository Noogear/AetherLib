package com.aether.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;

final class SqlSession implements SqlWriteSession {
    @FunctionalInterface
    interface SqlRunnable {
        void run() throws SQLException;
    }

    private final AetherDatabase database;
    private final Connection connection;
    private final PreparedStatementCache cache;
    private final ReentrantLock leaseLock;
    private long schemaVersion;
    private boolean sqliteInTransaction;

    SqlSession(AetherDatabase database, Connection connection, PreparedStatementCache cache, boolean lockable) {
        this.database = database;
        this.connection = connection;
        this.cache = cache;
        this.leaseLock = lockable ? new ReentrantLock() : null;
        this.schemaVersion = database.schemaVersion();
    }

    boolean tryAcquireLease() {
        return leaseLock.tryLock();
    }

    void releaseLease() {
        leaseLock.unlock();
    }

    boolean isSqliteInTransaction() {
        return sqliteInTransaction;
    }

    void setSqliteInTransaction(boolean inTransaction) {
        this.sqliteInTransaction = inTransaction;
    }

    /**
     * Activates real server-side streaming cursor fetch for unbounded scans across remote dialects:
     * <ul>
     *   <li>SQLite: streams natively via {@code sqlite3_step} (no-op).</li>
     *   <li>PostgreSQL: pgjdbc silently ignores {@code setFetchSize(n)} unless {@code autoCommit == false},
     *       so a temporary read transaction is opened and cleanly closed when needed.</li>
     *   <li>MySQL / MariaDB: binds {@code fetchSize} (paired with {@code useCursorFetch=true} on MySQL).</li>
     * </ul>
     */
    void withStreamingFetch(PreparedStatement ps, SqlRunnable action) throws SQLException {
        SqlDialect d = database.dialect();
        if (d == SqlDialect.SQLITE) {
            action.run();
            return;
        }
        boolean toggleAutoCommit = d == SqlDialect.POSTGRESQL && connection.getAutoCommit();
        if (toggleAutoCommit) {
            connection.setAutoCommit(false);
        }
        boolean completed = false;
        try {
            ps.setFetchSize(TableRepo.DEFAULT_FETCH_SIZE);
            try {
                action.run();
                completed = true;
            } finally {
                try {
                    ps.setFetchSize(0);
                } catch (SQLException ignored) {
                }
            }
        } finally {
            if (toggleAutoCommit && !connection.isClosed()) {
                try {
                    if (completed) {
                        connection.commit();
                    } else {
                        connection.rollback();
                    }
                } finally {
                    connection.setAutoCommit(true);
                }
            }
        }
    }

    @Override public Connection rawConnection() { return connection; }
    @Override public SqlDialect dialect() { return database.dialect(); }
    @Override public SqlCodecRegistry codecs() { return database.codecs(); }
    @Override public String table(String logicalName) { return database.table(TableMeta.identifier(logicalName)); }

    PreparedStatementCache statementCache() { return cache; }

    StatementLease prepare(String sql) throws SQLException {
        if (cache == null) {
            return StatementLease.uncached(connection.prepareStatement(sql));
        }
        long current = database.schemaVersion();
        if (schemaVersion != current) {
            invalidateStatements();
            schemaVersion = current;
        }
        return cache.acquire(sql);
    }

    void invalidateStatements() throws SQLException {
        if (cache != null) {
            cache.close();
        }
    }

    void schemaChanged() throws SQLException {
        database.schemaChanged();
        invalidateStatements();
        schemaVersion = database.schemaVersion();
    }

    void ddl(String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
        schemaChanged();
    }

    static boolean isDdl(String sql) {
        String command = sql.stripLeading().toUpperCase(Locale.ROOT);
        return command.startsWith("CREATE ") || command.startsWith("ALTER ") || command.startsWith("DROP ");
    }

    @Override
    public <R extends Record, ID> WriteRepo<R, ID> repo(TableMeta<R, ID> table) {
        return database.repo(table).bind(this);
    }

    @Override public <R extends Record> SelectQuery<R> select(TableMeta<R, ?> table) {
        return new SelectQuery<>(this, table);
    }

    @Override public <R extends Record, A> ProjectionSelect.One<R, A> select(Col<R, A> c1) {
        return new ProjectionSelect.One<>(this, c1);
    }

    @Override public <R extends Record, A, B> ProjectionSelect.Two<R, A, B> select(Col<R, A> c1, Col<R, B> c2) {
        return new ProjectionSelect.Two<>(this, c1, c2);
    }

    @Override public <R extends Record, A, B, C> ProjectionSelect.Three<R, A, B, C> select(Col<R, A> c1, Col<R, B> c2, Col<R, C> c3) {
        return new ProjectionSelect.Three<>(this, c1, c2, c3);
    }

    @Override public <R extends Record> UpdateQuery<R> update(TableMeta<R, ?> table) {
        return new UpdateQuery<>(this, table);
    }

    @Override public <R extends Record> DeleteQuery<R> delete(TableMeta<R, ?> table) {
        return new DeleteQuery<>(this, table);
    }

    @Override public NamedSqlQuery sql(String template) { return new NamedSqlQuery(this, template); }
    @Override public NamedSqlUpdate exec(String template) { return new NamedSqlUpdate(this, template); }

    @Override
    public void ensureTables(TableMeta<?, ?>... tables) throws SQLException {
        for (var metadata : tables) {
            ddl(metadata.createSql(database));
            ensureIndexes(metadata);
        }
    }

    @Override
    public void ensureColumn(TableMeta<?, ?> table, Col<?, ?> column) throws SQLException {
        String name = table(table.name());
        if (!SchemaMigrator.columnExists(connection, name, column.name())) {
            ddl("ALTER TABLE " + name + " ADD COLUMN " + column.definition(database));
        }
    }

    @Override
    public void ensureIndexes(TableMeta<?, ?> table) throws SQLException {
        boolean changed = false;
        for (var index : table.indexes()) {
            changed |= SchemaMigrator.ensureIndex(connection, dialect(), table(table.name()),
                    "idx_" + table(table.name()) + "_" + index.name(), index.unique(),
                    index.columns().toArray(String[]::new));
        }
        if (changed) {
            schemaChanged();
        }
    }
}
