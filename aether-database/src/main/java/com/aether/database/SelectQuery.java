package com.aether.database;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

public final class SelectQuery<R extends Record> {
    private final SqlSession session;
    private final TableMeta<R, ?> table;
    private final List<String> order = new ArrayList<>();
    private SqlExpr<R> predicate;
    private int limit;
    private int offset;

    SelectQuery(SqlSession session, TableMeta<R, ?> table) {
        this.session = session;
        this.table = table;
    }

    public SelectQuery<R> where(SqlExpr<R> predicate) { this.predicate = predicate; return this; }

    public SelectQuery<R> whereAnd(SqlExpr<R> extra) {
        this.predicate = this.predicate == null ? extra : this.predicate.and(extra);
        return this;
    }

    public <T> SelectQuery<R> after(Col<R, T> column, T cursor, boolean descending) {
        return whereAnd(SqlExpr.parameter(column, descending ? "<" : ">", cursor));
    }

    public SelectQuery<R> orderBy(Col<R, ?> column, boolean descending) {
        order.add(column.name() + (descending ? " DESC" : " ASC"));
        return this;
    }

    public SelectQuery<R> limit(int limit) {
        if (limit <= 0) throw new IllegalArgumentException("Limit must be positive");
        this.limit = limit;
        return this;
    }

    public SelectQuery<R> offset(int offset) {
        if (offset < 0) throw new IllegalArgumentException("Offset must be nonnegative");
        this.offset = offset;
        return this;
    }

    public long count() throws SQLException {
        return queryLong("SELECT COUNT(*) FROM " + from());
    }

    public long sumLong(Col<R, ? extends Number> column) throws SQLException {
        return queryLong("SELECT COALESCE(SUM(" + column.name() + "), 0) FROM " + from());
    }

    private long queryLong(String sql) throws SQLException {
        try (var lease = session.prepare(sql)) {
            if (predicate != null) predicate.bind(lease.statement(), 0, session.codecs());
            try (var rows = lease.statement().executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0L;
            }
        }
    }

    public boolean exists() throws SQLException {
        try (var lease = session.prepare("SELECT 1 FROM " + from() + " LIMIT 1")) {
            if (predicate != null) predicate.bind(lease.statement(), 0, session.codecs());
            try (var rows = lease.statement().executeQuery()) {
                return rows.next();
            }
        }
    }

    public Optional<R> first() throws SQLException {
        var values = new ArrayList<R>(1);
        scan(1, values::add);
        return values.isEmpty() ? Optional.empty() : Optional.of(values.getFirst());
    }

    public List<R> list() throws SQLException {
        var values = new ArrayList<R>();
        forEach(values::add);
        return values;
    }

    public void forEach(Consumer<R> visitor) throws SQLException {
        scan(limit, visitor);
    }

    private void scan(int max, Consumer<R> visitor) throws SQLException {
        if (offset != 0 && max == 0) throw new IllegalStateException("Offset requires a limit");
        // Parameterize LIMIT/OFFSET so paginated queries share one PreparedStatementCache slot.
        String sql = "SELECT " + table.allColumnsSql() + " FROM " + from()
                + (order.isEmpty() ? "" : " ORDER BY " + String.join(", ", order))
                + (max == 0 ? "" : (offset == 0 ? " LIMIT ?" : " LIMIT ? OFFSET ?"));
        try (var lease = session.prepare(sql)) {
            var ps = lease.statement();
            var codecs = session.codecs();
            int pos = predicate != null ? predicate.bind(ps, 0, codecs) : 0;
            if (max > 0) {
                ps.setInt(++pos, max);
                if (offset > 0) {
                    ps.setInt(++pos, offset);
                }
                try (var rows = ps.executeQuery()) {
                    while (rows.next()) visitor.accept(table.readRow(rows, 0, codecs));
                }
            } else {
                session.withStreamingFetch(ps, () -> {
                    try (var rows = ps.executeQuery()) {
                        while (rows.next()) visitor.accept(table.readRow(rows, 0, codecs));
                    }
                });
            }
        }
    }

    private String from() {
        return session.table(table.name()) + (predicate == null ? "" : " WHERE " + predicate.sql());
    }
}
