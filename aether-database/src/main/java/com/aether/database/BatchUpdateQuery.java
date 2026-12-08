package com.aether.database;

import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Parameterized JDBC batch UPDATE reusing a single cached {@code PreparedStatement}.
 */
public final class BatchUpdateQuery<R extends Record, E> {
    private final SqlSession session;
    private final TableMeta<R, ?> table;
    private final @Nullable Collection<E> boundItems;
    private final Map<Col<R, ?>, ItemAssignment<E>> assignments = new LinkedHashMap<>();
    private BatchPred<R, E> predicate;

    BatchUpdateQuery(SqlSession session, TableMeta<R, ?> table, @Nullable Collection<E> boundItems) {
        this.session = session;
        this.table = table;
        this.boundItems = boundItems;
    }

    public <T> BatchUpdateQuery<R, E> set(Col<R, T> column, Function<E, T> extractor) {
        return assign(column, extractor, "?");
    }

    public <T> BatchUpdateQuery<R, E> setConstant(Col<R, T> column, T value) {
        return assign(column, ignored -> value, "?");
    }

    public <T extends Number> BatchUpdateQuery<R, E> add(Col<R, T> column, Function<E, T> extractor) {
        return assign(column, extractor, column.name() + " + ?");
    }

    private <T> BatchUpdateQuery<R, E> assign(Col<R, T> column, Function<E, T> extractor, String expr) {
        Objects.requireNonNull(extractor, "extractor");
        if (column.key() || !table.columns().contains(column)) {
            throw new IllegalArgumentException("Column cannot be updated: " + column.name());
        }
        assignments.put(column, new ItemAssignment<>(column.name() + " = " + expr, (ps, offset, item, codecs) -> {
            column.bind(ps, offset + 1, extractor.apply(item), codecs);
            return offset + 1;
        }));
        return this;
    }

    public BatchUpdateQuery<R, E> where(BatchPred<R, E> predicate) {
        this.predicate = Objects.requireNonNull(predicate, "predicate");
        return this;
    }

    public <T> BatchUpdateQuery<R, E> whereEq(Col<R, T> column, Function<E, T> extractor) {
        return where(column.eqOf(extractor));
    }

    public void execute() throws SQLException {
        execute(TableRepo.DEFAULT_BATCH_SIZE);
    }

    public void execute(int batchSize) throws SQLException {
        if (boundItems == null) {
            throw new IllegalStateException("No batch items bound; call executeBatch(items)");
        }
        executeBatch(boundItems, batchSize);
    }

    public void executeBatch(Collection<E> items) throws SQLException {
        executeBatch(items, TableRepo.DEFAULT_BATCH_SIZE);
    }

    public void executeBatch(Collection<E> items, int batchSize) throws SQLException {
        if (assignments.isEmpty() || predicate == null) {
            throw new IllegalStateException("Batch update requires assignments and a predicate");
        }
        if (items.isEmpty()) {
            return;
        }
        String sql = "UPDATE " + session.table(table.name()) + " SET "
                + assignments.values().stream().map(ItemAssignment::sql).collect(Collectors.joining(", "))
                + " WHERE " + predicate.sql();
        var codecs = session.codecs();
        if (session.dialect() == SqlDialect.SQLITE) {
            try (var lease = session.prepare(sql)) {
                var ps = lease.statement();
                for (E item : items) {
                    int offset = 0;
                    for (var assignment : assignments.values()) {
                        offset = assignment.binding().bind(ps, offset, item, codecs);
                    }
                    predicate.bind(ps, offset, item, codecs);
                    ps.executeUpdate();
                }
            }
            return;
        }
        int chunk = Math.max(1, batchSize);
        try (var lease = session.prepare(sql)) {
            lease.markBatched();
            var ps = lease.statement();
            int buffered = 0;
            for (E item : items) {
                int offset = 0;
                for (var assignment : assignments.values()) {
                    offset = assignment.binding().bind(ps, offset, item, codecs);
                }
                predicate.bind(ps, offset, item, codecs);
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

    private record ItemAssignment<E>(String sql, BatchPred.ItemBinding<E> binding) {}
}
