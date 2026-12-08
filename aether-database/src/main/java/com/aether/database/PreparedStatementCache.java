package com.aether.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

final class PreparedStatementCache implements AutoCloseable {
    static final int DEFAULT_CAPACITY = 128;

    static final class CacheEntry {
        final String sql;
        final PreparedStatement statement;
        final int generation;
        boolean inUse;

        CacheEntry(String sql, PreparedStatement statement, int generation) {
            this.sql = sql;
            this.statement = statement;
            this.generation = generation;
        }
    }

    private final Connection connection;
    private final int capacity;
    private final LinkedHashMap<String, CacheEntry> entries = new LinkedHashMap<>(32, 0.75f, true);
    /** 1-slot reference-identity fast path avoiding SQL string hash/equals & LRU relink on repeated hot calls. */
    private CacheEntry lastHit;
    private int generation;
    private long hits;
    private long misses;
    private long invalidations;

    PreparedStatementCache(Connection connection) {
        this(connection, DEFAULT_CAPACITY);
    }

    PreparedStatementCache(Connection connection, int capacity) {
        this.connection = connection;
        this.capacity = Math.max(1, capacity);
    }

    long hits() { return hits; }
    long misses() { return misses; }
    long invalidations() { return invalidations; }
    int cachedCount() { return entries.size(); }

    StatementLease acquire(String sql) throws SQLException {
        CacheEntry fast = lastHit;
        if (fast != null && fast.sql == sql && !fast.inUse && fast.generation == generation) {
            fast.inUse = true;
            hits++;
            return StatementLease.pooled(this, fast);
        }
        CacheEntry existing = entries.get(sql);
        if (existing != null) {
            if (!existing.inUse) {
                existing.inUse = true;
                lastHit = existing;
                hits++;
                return StatementLease.pooled(this, existing);
            }
            // Reentrant nested execution of the exact same SQL: issue an uncached statement.
            misses++;
            return StatementLease.uncached(connection.prepareStatement(sql));
        }
        misses++;
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            evictOldestIdleToSize(capacity - 1);
        } catch (SQLException ex) {
            try {
                statement.close();
            } catch (SQLException closeEx) {
                ex.addSuppressed(closeEx);
            }
            throw ex;
        }
        CacheEntry created = new CacheEntry(sql, statement, generation);
        created.inUse = true;
        entries.put(sql, created);
        lastHit = created;
        return StatementLease.pooled(this, created);
    }

    void release(CacheEntry entry, boolean batched, boolean skipClearParams) throws SQLException {
        PreparedStatement statement = entry.statement;
        try {
            if (batched) {
                statement.clearBatch();
            }
            if (!skipClearParams) {
                statement.clearParameters();
            }
        } catch (SQLException failure) {
            entry.inUse = false;
            if (lastHit == entry) {
                lastHit = null;
            }
            entries.remove(entry.sql, entry);
            try {
                statement.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
        entry.inUse = false;
        if (entry.generation != generation) {
            if (lastHit == entry) {
                lastHit = null;
            }
            statement.close();
            return;
        }
        if (entries.size() > capacity) {
            evictOldestIdleToSize(capacity);
        }
    }

    private void evictOldestIdleToSize(int targetSize) throws SQLException {
        if (entries.size() <= targetSize) {
            return;
        }
        SQLException failure = null;
        Iterator<Map.Entry<String, CacheEntry>> it = entries.entrySet().iterator();
        while (entries.size() > targetSize && it.hasNext()) {
            CacheEntry candidate = it.next().getValue();
            if (candidate.inUse) {
                continue;
            }
            if (lastHit == candidate) {
                lastHit = null;
            }
            it.remove();
            try {
                candidate.statement.close();
            } catch (SQLException ex) {
                if (failure == null) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void close() throws SQLException {
        generation++;
        invalidations++;
        lastHit = null;
        SQLException failure = null;
        for (CacheEntry entry : entries.values()) {
            if (entry.inUse) {
                // Active statements will self-close upon release due to generation mismatch.
                continue;
            }
            try {
                entry.statement.close();
            } catch (SQLException ex) {
                if (failure == null) {
                    failure = ex;
                } else {
                    failure.addSuppressed(ex);
                }
            }
        }
        entries.clear();
        if (failure != null) {
            throw failure;
        }
    }
}
