package com.aether.database;

import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class UpdateQuery<R extends Record> {
    private final SqlSession session;
    private final TableMeta<R, ?> table;
    private final Map<Col<R, ?>, Assignment> assignments = new LinkedHashMap<>();
    private SqlExpr<R> predicate;

    UpdateQuery(SqlSession session, TableMeta<R, ?> table) {
        this.session = session;
        this.table = table;
    }

    public <T> UpdateQuery<R> set(Col<R, T> column, @org.jetbrains.annotations.Nullable T value) {
        return assign(column, value, "?");
    }

    public UpdateQuery<R> setNull(Col<R, ?> column) {
        return setNullInternal(column);
    }

    public <T extends Number> UpdateQuery<R> add(Col<R, T> column, T value) {
        return assign(column, value, column.name() + " + ?");
    }

    /** Starts a parameterized batch update over {@code items} (fixes element type {@code E} for method references). */
    public <E> BatchUpdateQuery<R, E> batch(Collection<E> items) {
        return new BatchUpdateQuery<>(session, table, items);
    }

    private <T> UpdateQuery<R> setNullInternal(Col<R, T> column) {
        return assign(column, null, "?");
    }

    private <T> UpdateQuery<R> assign(Col<R, T> column, T value, String expression) {
        if (column.key() || !table.columns().contains(column)) {
            throw new IllegalArgumentException("Column cannot be updated: " + column.name());
        }
        assignments.put(column, new Assignment(column.name() + " = " + expression, SqlExpr.binding(column, value)));
        return this;
    }

    public UpdateQuery<R> where(SqlExpr<R> predicate) { this.predicate = predicate; return this; }

    public int execute() throws SQLException {
        if (assignments.isEmpty() || predicate == null) {
            throw new IllegalStateException("Update requires assignments and a predicate");
        }
        String sql = "UPDATE " + session.table(table.name()) + " SET "
                + assignments.values().stream().map(Assignment::sql).collect(Collectors.joining(", "))
                + " WHERE " + predicate.sql();
        try (var lease = session.prepare(sql)) {
            var ps = lease.statement();
            int offset = 0;
            for (var assignment : assignments.values()) {
                offset = assignment.binding().bind(ps, offset, session.codecs());
            }
            predicate.bind(ps, offset, session.codecs());
            return ps.executeUpdate();
        }
    }

    private record Assignment(String sql, SqlExpr.Binding binding) {}
}
