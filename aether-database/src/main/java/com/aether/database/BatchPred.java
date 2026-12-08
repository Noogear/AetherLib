package com.aether.database;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Parameterized predicate bound per-item during {@link BatchUpdateQuery} execution.
 */
public sealed interface BatchPred<R, E> permits BatchPred.Composite {
    String sql();

    int bind(PreparedStatement statement, int offset, E item, SqlCodecRegistry codecs) throws SQLException;

    default BatchPred<R, E> and(BatchPred<R, E> other) {
        return new Composite<>("(" + sql() + ") AND (" + other.sql() + ")", List.of(this::bind, other::bind));
    }

    default BatchPred<R, E> and(SqlExpr<R> constant) {
        return new Composite<>("(" + sql() + ") AND (" + constant.sql() + ")",
                List.of(this::bind, (ps, offset, item, codecs) -> constant.bind(ps, offset, codecs)));
    }

    static <R, E, T> BatchPred<R, E> compare(Col<R, T> column, String operator, Function<E, T> extractor) {
        Objects.requireNonNull(extractor, "extractor");
        return new Composite<>(column.name() + " " + operator + " ?", List.of((ps, offset, item, codecs) -> {
            column.bind(ps, offset + 1, extractor.apply(item), codecs);
            return offset + 1;
        }));
    }

    @FunctionalInterface
    interface ItemBinding<E> {
        int bind(PreparedStatement statement, int offset, E item, SqlCodecRegistry codecs) throws SQLException;
    }

    record Composite<R, E>(String sql, List<ItemBinding<E>> bindings) implements BatchPred<R, E> {
        @Override
        public int bind(PreparedStatement statement, int offset, E item, SqlCodecRegistry codecs) throws SQLException {
            for (ItemBinding<E> binding : bindings) {
                offset = binding.bind(statement, offset, item, codecs);
            }
            return offset;
        }
    }
}
