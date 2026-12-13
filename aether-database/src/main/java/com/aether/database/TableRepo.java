package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class TableRepo<R extends Record, ID> implements WriteRepo<R, ID> {
    public static final int DEFAULT_BATCH_SIZE = 1_024;
    public static final int DEFAULT_FETCH_SIZE = 2_048;

    private final AetherDatabase database;
    private final TableMeta<R, ID> table;
    private final String tableName;
    private final List<String> insertNames;
    private final List<String> keyNames;
    private final List<String> updateNames;
    private final boolean hasBlobColumn;
    private final boolean hasBlobId;
    private final Col<R, ?> generatedKey;
    private final Col<R, ?> version;
    private final String select;
    private final String find;
    private final String exists;
    private final String count;
    private final String insert;
    private final String insertReturning;
    private final String ignore;
    private volatile String upsert;
    private final @Nullable PgBulkSupport.UnnestPlan<R> pgInsertUnnest;
    private final @Nullable PgBulkSupport.UnnestPlan<R> pgIgnoreUnnest;
    private final @Nullable PgBulkSupport.UnnestPlan<R> pgUpsertUnnest;
    private final String delete;
    private final String optimistic;
    private final Binder<R> rowBinder;
    private final Binder<ID> idBinder;

    TableRepo(AetherDatabase database, TableMeta<R, ID> table) {
        this.database = database;
        this.table = table;
        this.rowBinder = (ps, row) -> table.bindInsert(ps, 0, row, database.codecs());
        this.idBinder = (ps, id) -> table.bindId(ps, 0, id, database.codecs());
        this.tableName = database.table(TableMeta.identifier(table.name()));
        List<Col<R, ?>> inserts = table.columns().stream().filter(c -> !c.generated()).toList();
        List<Col<R, ?>> updates = inserts.stream().filter(c -> !c.key() && c.updatable()).toList();
        List<Col<R, ?>> keys = table.columns().stream().filter(Col::key).toList();
        this.version = table.columns().stream().filter(Col::version).findFirst().orElse(null);
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("Missing primary key for " + tableName);
        }
        this.generatedKey = keys.getFirst().generated() ? keys.getFirst() : null;
        this.insertNames = inserts.stream().map(Col::name).toList();
        this.keyNames = keys.stream().map(Col::name).toList();
        this.updateNames = updates.stream().map(Col::name).toList();
        this.hasBlobColumn = inserts.stream().anyMatch(c -> c.type() == byte[].class || "LONG_BLOB".equals(c.ddlType()));
        this.hasBlobId = keys.stream().anyMatch(c -> c.type() == byte[].class);

        String where = " WHERE " + keys.stream().map(c -> c.name() + " = ?").collect(Collectors.joining(" AND "));
        this.select = "SELECT " + table.allColumnsSql() + " FROM " + tableName;
        this.find = select + where;
        this.exists = "SELECT 1 FROM " + tableName + where + " LIMIT 1";
        this.count = "SELECT COUNT(*) FROM " + tableName;
        this.delete = "DELETE FROM " + tableName + where;
        this.insert = inserts.isEmpty()
                ? (database.dialect() == SqlDialect.MYSQL || database.dialect() == SqlDialect.MARIADB
                        ? "INSERT INTO " + tableName + " () VALUES ()" : "INSERT INTO " + tableName + " DEFAULT VALUES")
                : "INSERT INTO " + tableName + " (" + table.insertColumnsSql() + ") VALUES ("
                        + String.join(", ", Collections.nCopies(inserts.size(), "?")) + ")";
        this.insertReturning = generatedKey != null && database.dialect().supportsReturningOnInsert()
                ? insert + " RETURNING " + generatedKey.name()
                : null;
        if (generatedKey != null) {
            this.ignore = null;
            this.upsert = null;
        } else {
            this.ignore = database.dialect().upsertSql(tableName, insertNames, keyNames, List.of(), database.useMysqlRowAlias());
            this.upsert = database.dialect().upsertSql(tableName, insertNames, keyNames, updateNames, database.useMysqlRowAlias());
        }
        this.optimistic = version == null ? null : "UPDATE " + tableName + " SET "
                + updates.stream().map(c -> c.name() + " = ?").collect(Collectors.joining(", "))
                + where + " AND " + version.name() + " = ?";
        if (database.dialect() == SqlDialect.POSTGRESQL && !inserts.isEmpty()) {
            this.pgInsertUnnest = PgBulkSupport.tryBuildUnnestPlan(tableName, inserts, keyNames, updateNames, 0);
            this.pgIgnoreUnnest = generatedKey == null
                    ? PgBulkSupport.tryBuildUnnestPlan(tableName, inserts, keyNames, updateNames, 1) : null;
            this.pgUpsertUnnest = generatedKey == null
                    ? PgBulkSupport.tryBuildUnnestPlan(tableName, inserts, keyNames, updateNames, 2) : null;
        } else {
            this.pgInsertUnnest = null;
            this.pgIgnoreUnnest = null;
            this.pgUpsertUnnest = null;
        }
    }

    void refreshDialectSql() {
        if (generatedKey == null) {
            this.upsert = database.dialect().upsertSql(tableName, insertNames, keyNames, updateNames, database.useMysqlRowAlias());
        }
    }

    public String upsertSql() { return require(upsert); }
    public String insertSql() { return insert; }
    public String insertIgnoreSql() { return require(ignore); }
    public String selectAllSql() { return select; }
    public String findByIdSql() { return find; }
    public String optimisticUpdateSql() { return optimistic; }

    /**
     * Generates a conditional {@code ON CONFLICT ... DO UPDATE SET ... WHERE <predicate>} SQL statement
     * for SQLite / PostgreSQL (eliminating brittle string splicing like {@code indexOf("VALUES (")}).
     */
    public String conditionalUpsertSql(String conflictWhereClause) {
        Objects.requireNonNull(conflictWhereClause, "conflictWhereClause");
        String trimmed = conflictWhereClause.trim();
        if (trimmed.isEmpty()) {
            return upsertSql();
        }
        String base = upsertSql();
        if (database.dialect() == SqlDialect.SQLITE || database.dialect() == SqlDialect.POSTGRESQL) {
            return base + " WHERE " + trimmed;
        }
        return base;
    }

    /**
     * Executes a conditional upsert guarded by a conflict {@code WHERE} predicate (e.g., monotonic
     * version/timestamp guard on SQLite/PostgreSQL).
     */
    public int upsertWhere(R row, String conflictWhereClause) throws SQLException {
        Objects.requireNonNull(row, "row");
        String sql = conditionalUpsertSql(conflictWhereClause);
        return database.write(s -> executeOn((SqlSession) s, sql, row));
    }

    static String columns(List<? extends Col<?, ?>> columns) {
        return columns.stream().map(Col::name).collect(Collectors.joining(", "));
    }

    WriteRepo<R, ID> bind(SqlSession session) { return new Bound(session); }

    @Override public Optional<R> findById(ID id) throws SQLException { return database.read(s -> findByIdOn((SqlSession) s, id)); }
    @Override public List<R> findAll() throws SQLException { return database.read(s -> findAllOn((SqlSession) s)); }
    @Override public void findAll(Consumer<R> visitor) throws SQLException {
        database.read(s -> { findAllOn((SqlSession) s, visitor); return null; });
    }
    @Override public boolean existsById(ID id) throws SQLException { return database.read(s -> existsByIdOn((SqlSession) s, id)); }
    @Override public long count() throws SQLException { return database.read(s -> countOn((SqlSession) s)); }
    @Override public int insert(R row) throws SQLException { return database.write(s -> executeOn((SqlSession) s, insert, row)); }
    @Override public long insertReturningId(R row) throws SQLException { return database.write(s -> insertReturningIdOn((SqlSession) s, row)); }
    @Override public int insertIgnore(R row) throws SQLException { return database.write(s -> executeOn((SqlSession) s, require(ignore), row)); }
    @Override public int upsert(R row) throws SQLException { return database.write(s -> executeOn((SqlSession) s, require(upsert), row)); }
    @Override public int deleteById(ID id) throws SQLException { return database.write(s -> deleteByIdOn((SqlSession) s, id)); }
    @Override public boolean updateOptimistic(R before, R after) throws SQLException {
        return database.write(s -> updateOptimisticOn((SqlSession) s, before, after));
    }
    @Override public void insertBatch(Collection<R> rows) throws SQLException { insertBatch(rows, DEFAULT_BATCH_SIZE); }
    @Override public void insertBatch(Collection<R> rows, int batchSize) throws SQLException {
        if (rows.isEmpty()) return;
        database.transaction(s -> { rowBatchOn((SqlSession) s, insert, 0, rows, batchSize); return null; });
    }
    @Override public void insertIgnoreBatch(Collection<R> rows) throws SQLException { insertIgnoreBatch(rows, DEFAULT_BATCH_SIZE); }
    @Override public void insertIgnoreBatch(Collection<R> rows, int batchSize) throws SQLException {
        if (rows.isEmpty()) return;
        database.transaction(s -> { rowBatchOn((SqlSession) s, require(ignore), 1, rows, batchSize); return null; });
    }
    @Override public void upsertBatch(Collection<R> rows) throws SQLException { upsertBatch(rows, DEFAULT_BATCH_SIZE); }
    @Override public void upsertBatch(Collection<R> rows, int batchSize) throws SQLException {
        if (rows.isEmpty()) return;
        database.transaction(s -> { rowBatchOn((SqlSession) s, require(upsert), 2, rows, batchSize); return null; });
    }
    @Override public void deleteBatchByIds(Collection<ID> ids) throws SQLException { deleteBatchByIds(ids, DEFAULT_BATCH_SIZE); }
    @Override public void deleteBatchByIds(Collection<ID> ids, int batchSize) throws SQLException {
        if (ids.isEmpty()) return;
        database.transaction(s -> { batchOn((SqlSession) s, delete, ids, batchSize, idBinder); return null; });
    }

    // --- Async convenience methods ---

    public CompletableFuture<Optional<R>> findByIdAsync(ID id) { return database.readAsync(s -> findByIdOn((SqlSession) s, id)); }
    public CompletableFuture<List<R>> findAllAsync() { return database.readAsync(s -> findAllOn((SqlSession) s)); }
    public CompletableFuture<Boolean> existsByIdAsync(ID id) { return database.readAsync(s -> existsByIdOn((SqlSession) s, id)); }
    public CompletableFuture<Long> countAsync() { return database.readAsync(s -> countOn((SqlSession) s)); }
    public CompletableFuture<Integer> insertAsync(R row) { return database.writeAsync(s -> executeOn((SqlSession) s, insert, row)); }
    public CompletableFuture<Long> insertReturningIdAsync(R row) { return database.writeAsync(s -> insertReturningIdOn((SqlSession) s, row)); }
    public CompletableFuture<Integer> insertIgnoreAsync(R row) { return database.writeAsync(s -> executeOn((SqlSession) s, require(ignore), row)); }
    public CompletableFuture<Integer> upsertAsync(R row) { return database.writeAsync(s -> executeOn((SqlSession) s, require(upsert), row)); }
    public CompletableFuture<Boolean> updateOptimisticAsync(R before, R after) {
        return database.writeAsync(s -> updateOptimisticOn((SqlSession) s, before, after));
    }
    public CompletableFuture<Integer> deleteByIdAsync(ID id) { return database.writeAsync(s -> deleteByIdOn((SqlSession) s, id)); }

    // --- SQLite cross-call Group Commit async helpers (remote dialects delegate to transactionAsync) ---

    public CompletableFuture<Integer> insertGroupedAsync(R row) {
        return database.writeGroupedAsync(s -> executeOn((SqlSession) s, insert, row));
    }

    public CompletableFuture<Integer> insertIgnoreGroupedAsync(R row) {
        return database.writeGroupedAsync(s -> executeOn((SqlSession) s, require(ignore), row));
    }

    public CompletableFuture<Integer> upsertGroupedAsync(R row) {
        return database.writeGroupedAsync(s -> executeOn((SqlSession) s, require(upsert), row));
    }

    public CompletableFuture<Integer> deleteByIdGroupedAsync(ID id) {
        return database.writeGroupedAsync(s -> deleteByIdOn((SqlSession) s, id));
    }

    public CompletableFuture<Void> insertBatchAsync(Collection<R> rows) { return insertBatchAsync(rows, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> insertBatchAsync(Collection<R> rows, int batchSize) {
        return insertBatchAsyncOwned(List.copyOf(rows), batchSize);
    }

    /** Zero-copy variant for caller-owned, unshared lists (e.g. drained from {@link AppendBatcher}). */
    public CompletableFuture<Void> insertBatchAsyncOwned(List<R> ownedRows) {
        return insertBatchAsyncOwned(ownedRows, DEFAULT_BATCH_SIZE);
    }

    /** Zero-copy variant for caller-owned, unshared lists (e.g. drained from {@link AppendBatcher}). */
    public CompletableFuture<Void> insertBatchAsyncOwned(List<R> ownedRows, int batchSize) {
        if (ownedRows.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { rowBatchOn((SqlSession) s, insert, 0, ownedRows, batchSize); return null; });
    }

    public CompletableFuture<Void> insertIgnoreBatchAsync(Collection<R> rows) { return insertIgnoreBatchAsync(rows, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> insertIgnoreBatchAsync(Collection<R> rows, int batchSize) {
        return insertIgnoreBatchAsyncOwned(List.copyOf(rows), batchSize);
    }

    /** Zero-copy variant for caller-owned, unshared lists. */
    public CompletableFuture<Void> insertIgnoreBatchAsyncOwned(List<R> ownedRows) {
        return insertIgnoreBatchAsyncOwned(ownedRows, DEFAULT_BATCH_SIZE);
    }

    /** Zero-copy variant for caller-owned, unshared lists. */
    public CompletableFuture<Void> insertIgnoreBatchAsyncOwned(List<R> ownedRows, int batchSize) {
        if (ownedRows.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { rowBatchOn((SqlSession) s, require(ignore), 1, ownedRows, batchSize); return null; });
    }

    public CompletableFuture<Void> upsertBatchAsync(Collection<R> rows) { return upsertBatchAsync(rows, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> upsertBatchAsync(Collection<R> rows, int batchSize) {
        return upsertBatchAsyncOwned(List.copyOf(rows), batchSize);
    }

    /** Zero-copy variant for caller-owned, unshared lists (e.g. drained from {@link WriteBehindBatcher}). */
    public CompletableFuture<Void> upsertBatchAsyncOwned(List<R> ownedRows) {
        return upsertBatchAsyncOwned(ownedRows, DEFAULT_BATCH_SIZE);
    }

    /** Zero-copy variant for caller-owned, unshared lists (e.g. drained from {@link WriteBehindBatcher}). */
    public CompletableFuture<Void> upsertBatchAsyncOwned(List<R> ownedRows, int batchSize) {
        if (ownedRows.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { rowBatchOn((SqlSession) s, require(upsert), 2, ownedRows, batchSize); return null; });
    }

    public CompletableFuture<Void> deleteBatchByIdsAsync(Collection<ID> ids) { return deleteBatchByIdsAsync(ids, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> deleteBatchByIdsAsync(Collection<ID> ids, int batchSize) {
        return deleteBatchByIdsAsyncOwned(List.copyOf(ids), batchSize);
    }

    /** Zero-copy variant for caller-owned, unshared ID lists. */
    public CompletableFuture<Void> deleteBatchByIdsAsyncOwned(List<ID> ownedIds) {
        return deleteBatchByIdsAsyncOwned(ownedIds, DEFAULT_BATCH_SIZE);
    }

    /** Zero-copy variant for caller-owned, unshared ID lists. */
    public CompletableFuture<Void> deleteBatchByIdsAsyncOwned(List<ID> ownedIds, int batchSize) {
        if (ownedIds.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { batchOn((SqlSession) s, delete, ownedIds, batchSize, idBinder, !hasBlobId); return null; });
    }

    /**
     * Streams CSV rows straight into PostgreSQL via {@code COPY ... FROM STDIN (FORMAT CSV)}.
     * Throws {@link UnsupportedOperationException} on non-PostgreSQL dialects.
     */
    public long pgCopyInsertCsv(Reader csvReader) throws SQLException, IOException {
        if (database.dialect() != SqlDialect.POSTGRESQL) {
            throw new UnsupportedOperationException("pgCopyInsertCsv requires POSTGRESQL dialect");
        }
        String copySql = "COPY " + tableName + " (" + table.insertColumnsSql() + ") FROM STDIN (FORMAT CSV)";
        IOException[] ioErr = new IOException[1];
        long inserted = database.transaction(session -> {
            try {
                return PgBulkSupport.copyIn(session.rawConnection(), copySql, csvReader);
            } catch (IOException ex) {
                ioErr[0] = ex;
                throw new SQLException("PostgreSQL COPY I/O error", ex);
            }
        });
        if (ioErr[0] != null) throw ioErr[0];
        return inserted;
    }

    /**
     * Streams raw PostgreSQL {@code COPY ... FROM STDIN} payload (CSV / TEXT / BINARY) via {@code CopyManager}.
     */
    public long pgCopyInsert(String formatClause, InputStream data) throws SQLException, IOException {
        if (database.dialect() != SqlDialect.POSTGRESQL) {
            throw new UnsupportedOperationException("pgCopyInsert requires POSTGRESQL dialect");
        }
        String copySql = "COPY " + tableName + " (" + table.insertColumnsSql() + ") FROM STDIN " + formatClause;
        IOException[] ioErr = new IOException[1];
        long inserted = database.transaction(session -> {
            try {
                return PgBulkSupport.copyIn(session.rawConnection(), copySql, data);
            } catch (IOException ex) {
                ioErr[0] = ex;
                throw new SQLException("PostgreSQL COPY I/O error", ex);
            }
        });
        if (ioErr[0] != null) throw ioErr[0];
        return inserted;
    }

    private Optional<R> findByIdOn(SqlSession session, ID id) throws SQLException {
        try (var lease = session.prepare(find)) {
            if (!hasBlobId) lease.markFullBind();
            var ps = lease.statement();
            table.bindId(ps, 0, id, database.codecs());
            try (var rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(table.readRow(rs, 0, database.codecs())) : Optional.empty();
            }
        }
    }

    private List<R> findAllOn(SqlSession session) throws SQLException {
        var records = new ArrayList<R>();
        findAllOn(session, records::add);
        return records;
    }

    private void findAllOn(SqlSession session, Consumer<R> visitor) throws SQLException {
        try (var lease = session.prepare(select)) {
            lease.markFullBind();
            var ps = lease.statement();
            var codecs = database.codecs();
            session.withStreamingFetch(ps, () -> {
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        visitor.accept(table.readRow(rs, 0, codecs));
                    }
                }
            });
        }
    }

    private boolean existsByIdOn(SqlSession session, ID id) throws SQLException {
        try (var lease = session.prepare(exists)) {
            if (!hasBlobId) lease.markFullBind();
            table.bindId(lease.statement(), 0, id, database.codecs());
            try (var rs = lease.statement().executeQuery()) {
                return rs.next();
            }
        }
    }

    private long countOn(SqlSession session) throws SQLException {
        try (var lease = session.prepare(count)) {
            lease.markFullBind();
            try (var rs = lease.statement().executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private long insertReturningIdOn(SqlSession session, R row) throws SQLException {
        if (generatedKey == null) {
            throw new IllegalStateException("Table does not have a generated key: " + table.name());
        }
        if (insertReturning == null) {
            try (var ps = session.rawConnection().prepareStatement(insert, Statement.RETURN_GENERATED_KEYS)) {
                table.bindInsert(ps, 0, row, database.codecs());
                ps.executeUpdate();
                try (var rs = ps.getGeneratedKeys()) {
                    if (rs.next()) {
                        return rs.getLong(1);
                    }
                }
            }
        } else {
            try (var lease = session.prepare(insertReturning)) {
                table.bindInsert(lease.statement(), 0, row, database.codecs());
                try (var rs = lease.statement().executeQuery()) {
                    if (rs.next()) {
                        return rs.getLong(1);
                    }
                }
            }
        }
        throw new SQLException("Insert returned no generated key for " + table.name());
    }

    private boolean updateOptimisticOn(SqlSession session, R before, R after) throws SQLException {
        if (version == null) {
            throw new IllegalStateException("Missing @Version on " + table.name());
        }
        if (Objects.equals(version.getter().apply(before), version.getter().apply(after))) {
            throw new IllegalArgumentException("Optimistic update requires a new version");
        }
        try (var lease = session.prepare(optimistic)) {
            var ps = lease.statement();
            table.bindOptimisticUpdate(ps, before, after, database.codecs());
            return ps.executeUpdate() == 1;
        }
    }

    private int deleteByIdOn(SqlSession session, ID id) throws SQLException {
        try (var lease = session.prepare(delete)) {
            if (!hasBlobId) lease.markFullBind();
            table.bindId(lease.statement(), 0, id, database.codecs());
            return lease.statement().executeUpdate();
        }
    }

    private int executeOn(SqlSession session, String sql, R row) throws SQLException {
        try (var lease = session.prepare(sql)) {
            if (!hasBlobColumn) lease.markFullBind();
            table.bindInsert(lease.statement(), 0, row, database.codecs());
            return lease.statement().executeUpdate();
        }
    }

    private void rowBatchOn(SqlSession session, String singleSql, int kind, Collection<R> rows, int batchSize) throws SQLException {
        if (rows.isEmpty()) return;
        SqlDialect dialect = database.dialect();
        if (dialect == SqlDialect.POSTGRESQL && rows.size() >= PgBulkSupport.UNNEST_MIN_ROWS) {
            PgBulkSupport.UnnestPlan<R> plan = switch (kind) {
                case 0 -> pgInsertUnnest;
                case 1 -> pgIgnoreUnnest;
                default -> pgUpsertUnnest;
            };
            if (plan != null) {
                plan.execute(session, rows, batchSize);
                return;
            }
        }
        // On in-process SQLite (zero network RTT), stepping one cached PreparedStatement directly inside
        // the enclosing transaction avoids BOTH sqlite-jdbc's Object[] addBatch() primitive boxing AND
        // multi-VALUES VDBE bytecode bloat for wide ON CONFLICT statements.
        if (dialect == SqlDialect.SQLITE) {
            var codecs = database.codecs();
            try (var lease = session.prepare(singleSql)) {
                if (!hasBlobColumn) lease.markFullBind();
                var ps = lease.statement();
                for (R row : rows) {
                    table.bindInsert(ps, 0, row, codecs);
                    ps.executeUpdate();
                }
            }
            return;
        }
        batchOn(session, singleSql, rows, batchSize, rowBinder, !hasBlobColumn);
    }

    private <V> void batchOn(SqlSession session, String sql, Collection<V> values, int batchSize, Binder<V> binder) throws SQLException {
        batchOn(session, sql, values, batchSize, binder, !hasBlobId);
    }

    private <V> void batchOn(SqlSession session, String sql, Collection<V> values, int batchSize,
                             Binder<V> binder, boolean fullBind) throws SQLException {
        if (values.isEmpty()) {
            return;
        }
        if (database.dialect() == SqlDialect.SQLITE) {
            try (var lease = session.prepare(sql)) {
                if (fullBind) lease.markFullBind();
                var ps = lease.statement();
                for (V value : values) {
                    binder.bind(ps, value);
                    ps.executeUpdate();
                }
            }
            return;
        }
        int chunk = Math.max(1, batchSize);
        try (var lease = session.prepare(sql)) {
            lease.markBatched();
            if (fullBind) lease.markFullBind();
            var ps = lease.statement();
            int buffered = 0;
            for (V value : values) {
                binder.bind(ps, value);
                ps.addBatch();
                if (++buffered == chunk) {
                    ps.executeBatch();
                    buffered = 0;
                }
            }
            if (buffered > 0) {
                ps.executeBatch();
            }
        }
    }

    private final class Bound implements WriteRepo<R, ID> {
        private final SqlSession session;

        private Bound(SqlSession session) { this.session = session; }

        @Override public Optional<R> findById(ID id) throws SQLException { return findByIdOn(session, id); }
        @Override public List<R> findAll() throws SQLException { return findAllOn(session); }
        @Override public void findAll(Consumer<R> visitor) throws SQLException { findAllOn(session, visitor); }
        @Override public boolean existsById(ID id) throws SQLException { return existsByIdOn(session, id); }
        @Override public long count() throws SQLException { return countOn(session); }
        @Override public int insert(R row) throws SQLException { return executeOn(session, insert, row); }
        @Override public int insertIgnore(R row) throws SQLException { return executeOn(session, require(ignore), row); }
        @Override public int upsert(R row) throws SQLException { return executeOn(session, require(upsert), row); }
        @Override public long insertReturningId(R row) throws SQLException { return insertReturningIdOn(session, row); }
        @Override public boolean updateOptimistic(R before, R after) throws SQLException { return updateOptimisticOn(session, before, after); }
        @Override public int deleteById(ID id) throws SQLException { return deleteByIdOn(session, id); }
        @Override public void insertBatch(Collection<R> rows) throws SQLException { insertBatch(rows, DEFAULT_BATCH_SIZE); }
        @Override public void insertBatch(Collection<R> rows, int batchSize) throws SQLException { rowBatchOn(session, insert, 0, rows, batchSize); }
        @Override public void insertIgnoreBatch(Collection<R> rows) throws SQLException { insertIgnoreBatch(rows, DEFAULT_BATCH_SIZE); }
        @Override public void insertIgnoreBatch(Collection<R> rows, int batchSize) throws SQLException { rowBatchOn(session, require(ignore), 1, rows, batchSize); }
        @Override public void upsertBatch(Collection<R> rows) throws SQLException { upsertBatch(rows, DEFAULT_BATCH_SIZE); }
        @Override public void upsertBatch(Collection<R> rows, int batchSize) throws SQLException { rowBatchOn(session, require(upsert), 2, rows, batchSize); }
        @Override public void deleteBatchByIds(Collection<ID> ids) throws SQLException { deleteBatchByIds(ids, DEFAULT_BATCH_SIZE); }
        @Override public void deleteBatchByIds(Collection<ID> ids, int batchSize) throws SQLException { batchOn(session, delete, ids, batchSize, idBinder); }
    }

    private String require(String sql) {
        if (sql == null) {
            throw new IllegalStateException("Operation requires an explicit primary key: " + table.name());
        }
        return sql;
    }

    @FunctionalInterface
    private interface Binder<V> {
        void bind(PreparedStatement statement, V value) throws SQLException;
    }
}
