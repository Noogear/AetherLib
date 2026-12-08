package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Reusable write-behind SQL metadata KV store backed by a {@code WITHOUT ROWID} (on SQLite)
 * {@code (owner_id, meta_key, payload)} table with statement caching, concurrent WAL reads,
 * and automatic failure rollback protection via {@link WriteBehindBatcher}.
 */
public final class NamespacedMetaStore {

    private record EntryKey(String ownerId, String metaKey) {}

    private record Mutation(@Nullable String payload) {
        static final Mutation DELETE = new Mutation(null);
    }

    private static final class FlushSqlException extends RuntimeException {
        final SQLException cause;

        FlushSqlException(SQLException cause) {
            super(cause);
            this.cause = cause;
        }
    }

    private final AetherDatabase database;
    private final String tableName;
    private final String selectByOwnerSql;
    private final String selectAllSql;
    private final String deleteByOwnerSql;
    private final String deleteEntrySql;
    private final String upsertSql;
    private final WriteBehindBatcher<EntryKey, Mutation> batcher = new WriteBehindBatcher<>();

    public NamespacedMetaStore(AetherDatabase database, String baseTableName) {
        this.database = Objects.requireNonNull(database, "database");
        Objects.requireNonNull(baseTableName, "baseTableName");
        this.tableName = database.table(TableMeta.identifier(baseTableName));
        this.selectByOwnerSql = "SELECT meta_key, payload FROM " + tableName + " WHERE owner_id = ?";
        this.selectAllSql = "SELECT owner_id, meta_key, payload FROM " + tableName;
        this.deleteByOwnerSql = "DELETE FROM " + tableName + " WHERE owner_id = ?";
        this.deleteEntrySql = "DELETE FROM " + tableName + " WHERE owner_id = ? AND meta_key = ?";
        this.upsertSql = database.dialect().upsertSql(
                tableName,
                List.of("owner_id", "meta_key", "payload"),
                List.of("owner_id", "meta_key"),
                List.of("payload"),
                database.useMysqlRowAlias()
        );
    }

    public String tableName() {
        return tableName;
    }

    public void ensureTable() throws SQLException {
        database.writeVoid(this::ensureTable);
    }

    public void ensureTable(SqlWriteSession session) throws SQLException {
        SqlDialect dialect = database.dialect();
        String suffix = dialect == SqlDialect.SQLITE ? " WITHOUT ROWID" : "";
        ((SqlSession) session).ddl("CREATE TABLE IF NOT EXISTS " + tableName + " ("
                + "owner_id " + dialect.varcharType(64) + " NOT NULL, "
                + "meta_key " + dialect.varcharType(128) + " NOT NULL, "
                + "payload " + dialect.textType() + " NOT NULL, "
                + "PRIMARY KEY (owner_id, meta_key)"
                + ")" + suffix);
    }

    public void queuePut(String ownerId, String metaKey, String payload) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(metaKey, "metaKey");
        Objects.requireNonNull(payload, "payload");
        batcher.markDirty(new EntryKey(ownerId, metaKey), new Mutation(payload));
    }

    public void queueRemove(String ownerId, String metaKey) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(metaKey, "metaKey");
        batcher.markDirty(new EntryKey(ownerId, metaKey), Mutation.DELETE);
    }

    public boolean hasPendingWrites() {
        return batcher.isDirty();
    }

    public int flushSync() throws SQLException {
        try {
            return batcher.flushAll(batch -> {
                try {
                    applyBatch(batch);
                } catch (SQLException ex) {
                    throw new FlushSqlException(ex);
                }
            });
        } catch (FlushSqlException wrapped) {
            throw wrapped.cause;
        }
    }

    public CompletableFuture<Integer> flushAsync() {
        if (!batcher.isDirty()) {
            return CompletableFuture.completedFuture(0);
        }
        return database.writeAsync(ignored -> flushSync());
    }

    public Map<String, String> loadForOwner(String ownerId) throws SQLException {
        Objects.requireNonNull(ownerId, "ownerId");
        return database.read(session -> {
            SqlSession internal = (SqlSession) session;
            Map<String, String> out = new LinkedHashMap<>();
            try (var lease = internal.prepare(selectByOwnerSql)) {
                var ps = lease.statement();
                ps.setString(1, ownerId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(rs.getString(1), rs.getString(2));
                    }
                }
            }
            return out;
        });
    }

    public Map<String, Map<String, String>> loadAll() throws SQLException {
        return database.read(session -> {
            SqlSession internal = (SqlSession) session;
            Map<String, Map<String, String>> out = new LinkedHashMap<>();
            try (var lease = internal.prepare(selectAllSql)) {
                lease.markFullBind();
                var ps = lease.statement();
                internal.withStreamingFetch(ps, () -> {
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.computeIfAbsent(rs.getString(1), k -> new LinkedHashMap<>())
                                    .put(rs.getString(2), rs.getString(3));
                        }
                    }
                });
            }
            return out;
        });
    }

    public void deleteAllForOwner(String ownerId) throws SQLException {
        Objects.requireNonNull(ownerId, "ownerId");
        database.writeVoid(session -> {
            SqlSession internal = (SqlSession) session;
            try (var lease = internal.prepare(deleteByOwnerSql)) {
                lease.statement().setString(1, ownerId);
                lease.statement().executeUpdate();
            }
        });
    }

    private void applyBatch(Map<EntryKey, Mutation> batch) throws SQLException {
        database.transaction(session -> {
            SqlSession internal = (SqlSession) session;
            try (var upsertLease = internal.prepare(upsertSql);
                 var deleteLease = internal.prepare(deleteEntrySql)) {
                var upsert = upsertLease.statement();
                var delete = deleteLease.statement();
                int upserts = 0;
                int deletes = 0;
                for (Map.Entry<EntryKey, Mutation> entry : batch.entrySet()) {
                    EntryKey key = entry.getKey();
                    Mutation mut = entry.getValue();
                    if (mut.payload() != null) {
                        upsertLease.markBatched();
                        upsert.setString(1, key.ownerId());
                        upsert.setString(2, key.metaKey());
                        upsert.setString(3, mut.payload());
                        upsert.addBatch();
                        if (++upserts == TableRepo.DEFAULT_BATCH_SIZE) {
                            upsert.executeBatch();
                            upserts = 0;
                        }
                    } else {
                        deleteLease.markBatched();
                        delete.setString(1, key.ownerId());
                        delete.setString(2, key.metaKey());
                        delete.addBatch();
                        if (++deletes == TableRepo.DEFAULT_BATCH_SIZE) {
                            delete.executeBatch();
                            deletes = 0;
                        }
                    }
                }
                if (upserts > 0) {
                    upsert.executeBatch();
                }
                if (deletes > 0) {
                    delete.executeBatch();
                }
            }
            return null;
        });
    }
}
