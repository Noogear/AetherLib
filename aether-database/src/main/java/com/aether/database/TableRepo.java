package com.aether.database;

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
    static final int DEFAULT_BATCH_SIZE = 256;
    static final int DEFAULT_FETCH_SIZE = 256;

    private final AetherDatabase database;
    private final TableMeta<R, ID> table;
    private final String tableName;
    private final List<String> insertNames;
    private final List<String> keyNames;
    private final List<String> updateNames;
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
    private final int sqliteMultiRows;
    private volatile String insertMulti;
    private volatile String ignoreMulti;
    private volatile String upsertMulti;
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
        this.sqliteMultiRows = database.dialect() == SqlDialect.SQLITE && !inserts.isEmpty()
                ? Math.min(32, Math.max(1, 900 / inserts.size())) : 1;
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

    public CompletableFuture<Void> insertBatchAsync(Collection<R> rows) { return insertBatchAsync(rows, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> insertBatchAsync(Collection<R> rows, int batchSize) {
        var snapshot = List.copyOf(rows);
        if (snapshot.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { rowBatchOn((SqlSession) s, insert, 0, snapshot, batchSize); return null; });
    }

    public CompletableFuture<Void> insertIgnoreBatchAsync(Collection<R> rows) { return insertIgnoreBatchAsync(rows, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> insertIgnoreBatchAsync(Collection<R> rows, int batchSize) {
        var snapshot = List.copyOf(rows);
        if (snapshot.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { rowBatchOn((SqlSession) s, require(ignore), 1, snapshot, batchSize); return null; });
    }

    public CompletableFuture<Void> upsertBatchAsync(Collection<R> rows) { return upsertBatchAsync(rows, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> upsertBatchAsync(Collection<R> rows, int batchSize) {
        var snapshot = List.copyOf(rows);
        if (snapshot.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { rowBatchOn((SqlSession) s, require(upsert), 2, snapshot, batchSize); return null; });
    }

    public CompletableFuture<Void> deleteBatchByIdsAsync(Collection<ID> ids) { return deleteBatchByIdsAsync(ids, DEFAULT_BATCH_SIZE); }
    public CompletableFuture<Void> deleteBatchByIdsAsync(Collection<ID> ids, int batchSize) {
        var snapshot = List.copyOf(ids);
        if (snapshot.isEmpty()) return CompletableFuture.completedFuture(null);
        return database.transactionAsync(s -> { batchOn((SqlSession) s, delete, snapshot, batchSize, idBinder); return null; });
    }

    private Optional<R> findByIdOn(SqlSession session, ID id) throws SQLException {
        try (var lease = session.prepare(find)) {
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
            var ps = lease.statement();
            if (database.dialect() != SqlDialect.SQLITE) {
                ps.setFetchSize(DEFAULT_FETCH_SIZE);
            }
            var codecs = database.codecs();
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    visitor.accept(table.readRow(rs, 0, codecs));
                }
            }
        }
    }

    private boolean existsByIdOn(SqlSession session, ID id) throws SQLException {
        try (var lease = session.prepare(exists)) {
            table.bindId(lease.statement(), 0, id, database.codecs());
            try (var rs = lease.statement().executeQuery()) {
                return rs.next();
            }
        }
    }

    private long countOn(SqlSession session) throws SQLException {
        try (var lease = session.prepare(count); var rs = lease.statement().executeQuery()) {
            rs.next();
            return rs.getLong(1);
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
            table.bindId(lease.statement(), 0, id, database.codecs());
            return lease.statement().executeUpdate();
        }
    }

    private int executeOn(SqlSession session, String sql, R row) throws SQLException {
        try (var lease = session.prepare(sql)) {
            table.bindInsert(lease.statement(), 0, row, database.codecs());
            return lease.statement().executeUpdate();
        }
    }

    private void rowBatchOn(SqlSession session, String singleSql, int kind, Collection<R> rows, int batchSize) throws SQLException {
        if (rows.isEmpty()) return;
        int multi = sqliteMultiRows;
        if (multi <= 1 || rows.size() < multi) {
            batchOn(session, singleSql, rows, batchSize, rowBinder);
            return;
        }
        String multiSql = resolveSqliteMultiSql(kind, multi);
        int cols = insertNames.size();
        var codecs = database.codecs();
        List<R> remainder = null;
        var it = rows.iterator();
        int remaining = rows.size();
        try (var lease = session.prepare(multiSql)) {
            var ps = lease.statement();
            while (remaining >= multi) {
                for (int r = 0; r < multi; r++) {
                    table.bindInsert(ps, r * cols, it.next(), codecs);
                }
                ps.executeUpdate();
                remaining -= multi;
            }
        }
        if (remaining > 0) {
            remainder = new ArrayList<>(remaining);
            while (it.hasNext()) remainder.add(it.next());
            batchOn(session, singleSql, remainder, batchSize, rowBinder);
        }
    }

    private String resolveSqliteMultiSql(int kind, int multi) {
        String existing = switch (kind) { case 0 -> insertMulti; case 1 -> ignoreMulti; default -> upsertMulti; };
        if (existing != null) return existing;
        String tuple = "(" + String.join(", ", Collections.nCopies(insertNames.size(), "?")) + ")";
        String values = String.join(", ", Collections.nCopies(multi, tuple));
        String head = "INSERT INTO " + tableName + " (" + table.insertColumnsSql() + ") VALUES " + values;
        String built = switch (kind) {
            case 0 -> head;
            case 1 -> head + " ON CONFLICT(" + String.join(", ", keyNames) + ") DO NOTHING";
            default -> updateNames.isEmpty()
                    ? head + " ON CONFLICT(" + String.join(", ", keyNames) + ") DO NOTHING"
                    : head + " ON CONFLICT(" + String.join(", ", keyNames) + ") DO UPDATE SET "
                            + updateNames.stream().map(c -> c + " = excluded." + c).collect(Collectors.joining(", "));
        };
        if (kind == 0) insertMulti = built;
        else if (kind == 1) ignoreMulti = built;
        else upsertMulti = built;
        return built;
    }

    private <V> void batchOn(SqlSession session, String sql, Collection<V> values, int batchSize, Binder<V> binder) throws SQLException {
        if (values.isEmpty()) {
            return;
        }
        int chunk = Math.max(1, batchSize);
        try (var lease = session.prepare(sql)) {
            lease.markBatched();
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
