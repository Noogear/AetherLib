package com.aether.database;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

public final class NamedSqlQuery extends NamedSql<NamedSqlQuery> {
    NamedSqlQuery(SqlSession session, String template) { super(session, template); }
    @Override NamedSqlQuery self() { return this; }

    public <R extends Record> List<R> list(TableMeta<R, ?> table) throws SQLException {
        var codecs = session.codecs();
        return list(rows -> table.readRow(rows, 0, codecs));
    }

    public <R extends Record> Optional<R> first(TableMeta<R, ?> table) throws SQLException {
        var codecs = session.codecs();
        return first(rows -> table.readRow(rows, 0, codecs));
    }

    public <R extends Record> void forEach(TableMeta<R, ?> table, Consumer<R> visitor) throws SQLException {
        var codecs = session.codecs();
        forEach(rows -> visitor.accept(table.readRow(rows, 0, codecs)));
    }

    public <T> List<T> list(RowMapper<T> mapper) throws SQLException {
        List<T> values = new ArrayList<>();
        forEach(rows -> values.add(mapper.read(rows)));
        return values;
    }

    public <T> Optional<T> first(RowMapper<T> mapper) throws SQLException {
        var rendered = render();
        try (var lease = session.prepare(rendered.sql())) {
            var ps = lease.statement();
            rendered.bind(ps, session.codecs());
            try (var rows = ps.executeQuery()) {
                return rows.next() ? Optional.ofNullable(mapper.read(rows)) : Optional.empty();
            }
        }
    }

    public void forEach(RowConsumer consumer) throws SQLException {
        var rendered = render();
        try (var lease = session.prepare(rendered.sql())) {
            var ps = lease.statement();
            rendered.bind(ps, session.codecs());
            try (var rows = ps.executeQuery()) {
                while (rows.next()) {
                    consumer.accept(rows);
                }
            }
        }
    }

    public long scalarLong(long defaultValue) throws SQLException {
        var rendered = render();
        try (var lease = session.prepare(rendered.sql())) {
            var ps = lease.statement();
            rendered.bind(ps, session.codecs());
            try (var rows = ps.executeQuery()) {
                return rows.next() ? rows.getLong(1) : defaultValue;
            }
        }
    }

    public int scalarInt(int defaultValue) throws SQLException {
        var rendered = render();
        try (var lease = session.prepare(rendered.sql())) {
            var ps = lease.statement();
            rendered.bind(ps, session.codecs());
            try (var rows = ps.executeQuery()) {
                return rows.next() ? rows.getInt(1) : defaultValue;
            }
        }
    }

    @FunctionalInterface
    public interface RowMapper<T> {
        T read(ResultSet rows) throws SQLException;
    }

    @FunctionalInterface
    public interface RowConsumer {
        void accept(ResultSet rows) throws SQLException;
    }
}
