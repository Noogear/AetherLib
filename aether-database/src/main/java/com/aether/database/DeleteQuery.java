package com.aether.database;

import java.sql.SQLException;
import java.util.Collection;

public final class DeleteQuery<R extends Record> {
    private final SqlSession session;
    private final TableMeta<R, ?> table;
    private SqlExpr<R> predicate;

    DeleteQuery(SqlSession session, TableMeta<R, ?> table) {
        this.session = session;
        this.table = table;
    }

    public DeleteQuery<R> where(SqlExpr<R> predicate) { this.predicate = predicate; return this; }

    public int execute() throws SQLException {
        if (predicate == null) {
            throw new IllegalStateException("Delete requires a predicate");
        }
        try (var lease = session.prepare("DELETE FROM " + session.table(table.name()) + " WHERE " + predicate.sql())) {
            predicate.bind(lease.statement(), 0, session.codecs());
            return lease.statement().executeUpdate();
        }
    }

    public int executeAll() throws SQLException {
        try (var lease = session.prepare("DELETE FROM " + session.table(table.name()))) {
            return lease.statement().executeUpdate();
        }
    }

    /**
     * Deletes all rows matching any value in {@code values} on {@code column} using a single cached
     * {@code DELETE FROM ... WHERE col = ?} batched statement, avoiding variable-length {@code IN (...)}
     * SQL cache churn and bind-parameter limits.
     */
    public <T> void executeBatchBy(Col<R, T> column, Collection<T> values) throws SQLException {
        executeBatchBy(column, values, TableRepo.DEFAULT_BATCH_SIZE);
    }

    public <T> void executeBatchBy(Col<R, T> column, Collection<T> values, int batchSize) throws SQLException {
        if (values.isEmpty()) {
            return;
        }
        String sql = "DELETE FROM " + session.table(table.name()) + " WHERE " + column.name() + " = ?";
        var codecs = session.codecs();
        if (session.dialect() == SqlDialect.SQLITE) {
            try (var lease = session.prepare(sql)) {
                if (column.type() != byte[].class) lease.markFullBind();
                var ps = lease.statement();
                for (T value : values) {
                    column.bind(ps, 1, value, codecs);
                    ps.executeUpdate();
                }
            }
            return;
        }
        int chunk = Math.max(1, batchSize);
        try (var lease = session.prepare(sql)) {
            lease.markBatched();
            if (column.type() != byte[].class) lease.markFullBind();
            var ps = lease.statement();
            int buffered = 0;
            for (T value : values) {
                column.bind(ps, 1, value, codecs);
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
}
