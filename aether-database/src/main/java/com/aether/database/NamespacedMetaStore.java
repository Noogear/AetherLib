package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Reusable write-behind SQL metadata KV store backed by a {@code (owner_id, meta_key, payload)} table.
 * Suitable for island metadata, player metadata, pet/minion metadata, and addon extension data.
 */
public final class NamespacedMetaStore {

    private record EntryKey(String ownerId, String metaKey) {
    }

    private record Mutation(@Nullable String payload) {
        static final Mutation DELETE = new Mutation(null);
    }

    private final AetherDatabase database;
    private final String tableName;
    private final WriteBehindBatcher<EntryKey, Mutation> batcher = new WriteBehindBatcher<>();

    public NamespacedMetaStore(AetherDatabase database, String baseTableName) {
        this.database = Objects.requireNonNull(database, "database");
        Objects.requireNonNull(baseTableName, "baseTableName");
        this.tableName = database.table(baseTableName);
    }

    public String tableName() {
        return tableName;
    }

    public void ensureTable() throws SQLException {
        database.execute(this::ensureTable);
    }

    public void ensureTable(Connection conn) throws SQLException {
        SqlDialect dialect = database.dialect();
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS " + tableName + " ("
                    + "owner_id VARCHAR(64) NOT NULL, "
                    + "meta_key VARCHAR(128) NOT NULL, "
                    + "payload " + dialect.textType() + " NOT NULL, "
                    + "PRIMARY KEY (owner_id, meta_key)"
                    + ")");
        }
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
        SQLException[] failure = {null};
        int count = batcher.flushAll(batch -> {
            try {
                applyBatch(batch);
            } catch (SQLException ex) {
                failure[0] = ex;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
        return count;
    }

    public CompletableFuture<Integer> flushAsync(Executor executor) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return flushSync();
            } catch (SQLException ex) {
                throw new java.util.concurrent.CompletionException(ex);
            }
        }, executor);
    }

    public Map<String, String> loadForOwner(String ownerId) throws SQLException {
        Objects.requireNonNull(ownerId, "ownerId");
        return database.withConnection(conn -> {
            Map<String, String> out = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT meta_key, payload FROM " + tableName + " WHERE owner_id = ?")) {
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
        return database.withConnection(conn -> {
            Map<String, Map<String, String>> out = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT owner_id, meta_key, payload FROM " + tableName);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getString(1), k -> new LinkedHashMap<>())
                            .put(rs.getString(2), rs.getString(3));
                }
            }
            return out;
        });
    }

    public void deleteAllForOwner(String ownerId) throws SQLException {
        Objects.requireNonNull(ownerId, "ownerId");
        database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM " + tableName + " WHERE owner_id = ?")) {
                ps.setString(1, ownerId);
                ps.executeUpdate();
            }
        });
    }

    private void applyBatch(Map<EntryKey, Mutation> batch) throws SQLException {
        String upsertSql = database.dialect().upsertSql(
                tableName,
                List.of("owner_id", "meta_key", "payload"),
                List.of("owner_id", "meta_key"),
                List.of("payload")
        );
        String deleteSql = "DELETE FROM " + tableName + " WHERE owner_id = ? AND meta_key = ?";
        database.executeTransaction(conn -> {
            try (PreparedStatement upsert = conn.prepareStatement(upsertSql);
                 PreparedStatement delete = conn.prepareStatement(deleteSql)) {
                boolean hasUpserts = false;
                boolean hasDeletes = false;
                for (Map.Entry<EntryKey, Mutation> entry : batch.entrySet()) {
                    EntryKey key = entry.getKey();
                    Mutation mut = entry.getValue();
                    if (mut.payload() != null) {
                        upsert.setString(1, key.ownerId());
                        upsert.setString(2, key.metaKey());
                        upsert.setString(3, mut.payload());
                        upsert.addBatch();
                        hasUpserts = true;
                    } else {
                        delete.setString(1, key.ownerId());
                        delete.setString(2, key.metaKey());
                        delete.addBatch();
                        hasDeletes = true;
                    }
                }
                if (hasUpserts) {
                    upsert.executeBatch();
                }
                if (hasDeletes) {
                    delete.executeBatch();
                }
            }
        });
    }
}
