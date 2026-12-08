package com.aether.database;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

public sealed interface SqlExpr<R> permits SqlExpr.Condition {
    String sql();
    int bind(PreparedStatement statement, int offset, SqlCodecRegistry codecs) throws SQLException;

    default SqlExpr<R> and(SqlExpr<R> other) { return join("AND", other); }
    default SqlExpr<R> or(SqlExpr<R> other) { return join("OR", other); }
    default SqlExpr<R> not() { return new Condition<>("NOT (" + sql() + ")", List.of(this::bind)); }

    private SqlExpr<R> join(String operator, SqlExpr<R> other) {
        return new Condition<>("(" + sql() + ") " + operator + " (" + other.sql() + ")",
                List.of(this::bind, other::bind));
    }

    static <R> SqlExpr<R> raw(String sql, Object... parameters) {
        if (parameters.length == 0) {
            return new Condition<>(sql, List.of());
        }
        List<Binding> bindings = new ArrayList<>(parameters.length);
        for (Object value : parameters) {
            bindings.add((ps, offset, codecs) -> {
                codecs.writeValue(ps, offset + 1, value);
                return offset + 1;
            });
        }
        return new Condition<>(sql, bindings);
    }

    static <R, T> SqlExpr<R> parameter(Col<R, T> column, String operator, T value) {
        return new Condition<>(column.name() + " " + operator + " ?", List.of(binding(column, value)));
    }

    static <R> SqlExpr<R> likeEscaped(Col<R, String> column, String escapedPattern) {
        return new Condition<>(column.name() + " LIKE ? ESCAPE '!'", List.of(binding(column, escapedPattern)));
    }

    static <R, T> SqlExpr<R> membership(Col<R, T> column, Collection<T> values, boolean negate) {
        if (values.isEmpty()) {
            return raw(negate ? "1 = 1" : "1 = 0");
        }
        List<Binding> bindings = new ArrayList<>(values.size());
        for (T value : values) {
            bindings.add(binding(column, value));
        }
        return new Condition<>(column.name() + (negate ? " NOT IN (" : " IN (")
                + String.join(", ", Collections.nCopies(values.size(), "?")) + ")", bindings);
    }

    static <R, T> Binding binding(Col<R, T> column, T value) {
        return (ps, offset, codecs) -> {
            column.bind(ps, offset + 1, value, codecs);
            return offset + 1;
        };
    }

    @FunctionalInterface
    interface Binding {
        int bind(PreparedStatement statement, int offset, SqlCodecRegistry codecs) throws SQLException;
    }

    record Condition<R>(String sql, List<Binding> bindings) implements SqlExpr<R> {
        @Override
        public int bind(PreparedStatement statement, int offset, SqlCodecRegistry codecs) throws SQLException {
            for (Binding binding : bindings) {
                offset = binding.bind(statement, offset, codecs);
            }
            return offset;
        }
    }
}
