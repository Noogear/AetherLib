package com.aether.database;

import java.sql.PreparedStatement;
import java.sql.SQLException;

final class StatementLease implements AutoCloseable {
    private final PreparedStatement statement;
    private final PreparedStatementCache cache;
    private final PreparedStatementCache.CacheEntry entry;
    private boolean batched;

    private StatementLease(PreparedStatement statement,
                           PreparedStatementCache cache,
                           PreparedStatementCache.CacheEntry entry) {
        this.statement = statement;
        this.cache = cache;
        this.entry = entry;
    }

    static StatementLease uncached(PreparedStatement statement) {
        return new StatementLease(statement, null, null);
    }

    static StatementLease pooled(PreparedStatementCache cache, PreparedStatementCache.CacheEntry entry) {
        return new StatementLease(entry.statement, cache, entry);
    }

    PreparedStatement statement() {
        return statement;
    }

    void markBatched() {
        this.batched = true;
    }

    boolean isBatched() {
        return batched;
    }

    @Override
    public void close() throws SQLException {
        if (cache != null) {
            cache.release(entry, batched);
        } else {
            statement.close();
        }
    }
}
