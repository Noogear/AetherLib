package com.aether.database;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

public final class SelectQuery<R extends Record> {
    private final SqlSession session;
    private final TableMeta<R, ?> table;
    private final List<String> order = new ArrayList<>();
    private SqlExpr<R> predicate;
    private int limit;
    private int offset;
    private boolean forUpdate;

    SelectQuery(SqlSession session, TableMeta<R, ?> table) {
        this.session = session;
        this.table = table;
    }

    public SelectQuery<R> where(SqlExpr<R> predicate) { this.predicate = predicate; return this; }

    public SelectQuery<R> whereAnd(SqlExpr<R> extra) {
        this.predicate = this.predicate == null ? extra : this.predicate.and(extra);
        return this;
    }

    /** Keyset/cursor pagination predicate: adds {@code column < cursor} (DESC) or {@code column > cursor} (ASC). */
    public <T> SelectQuery<R> after(Col<R, T> column, T cursor, boolean descending) {
        return whereAnd(SqlExpr.parameter(column, descending ? "<" : ">", cursor));
    }

    public SelectQuery<R> orderBy(Col<R, ?> column, boolean descending) {
        order.add(column.name() + (descending ? " DESC" : " ASC"));
        return this;
    }

    public SelectQuery<R> limit(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("Limit must be positive");
        }
        this.limit = limit;
        return this;
    }

    public SelectQuery<R> offset(int offset) {
        if (offset < 0) {
            throw new IllegalArgumentException("Offset must be nonnegative");
        }
        this.offset = offset;
        return this;
    }

    public SelectQuery<R> forUpdate() {
        this.forUpdate = true;
        return this;
    }

    public long count() throws SQLException {
        try (var lease = session.prepare("SELECT COUNT(*) FROM " + from())) {
            if (predicate != null) {
                predicate.bind(lease.statement(), 0, session.codecs());
            }
            try (var rows = lease.statement().executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    public long sumLong(NumericCol<R, ?> column) throws SQLException {
        try (var lease = session.prepare("SELECT COALESCE(SUM(" + column.name() + "), 0) FROM " + from())) {
            if (predicate != null) {
                predicate.bind(lease.statement(), 0, session.codecs());
            }
            try (var rows = lease.statement().executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0L;
            }
        }
    }

    public double avgDouble(NumericCol<R, ?> column) throws SQLException {
        try (var lease = session.prepare("SELECT COALESCE(AVG(" + column.name() + "), 0.0) FROM " + from())) {
            if (predicate != null) {
                predicate.bind(lease.statement(), 0, session.codecs());
            }
            try (var rows = lease.statement().executeQuery()) {
                return rows.next() ? rows.getDouble(1) : 0.0;
            }
        }
    }

    public <G> Map<G, Long> groupSumLong(Col<R, G> groupBy, NumericCol<R, ?> sumCol) throws SQLException {
        String sql = "SELECT " + groupBy.name() + ", COALESCE(SUM(" + sumCol.name() + "), 0) FROM " + from()
                + " GROUP BY " + groupBy.name();
        try (var lease = session.prepare(sql)) {
            var codecs = session.codecs();
            if (predicate != null) {
                predicate.bind(lease.statement(), 0, codecs);
            }
            Map<G, Long> out = new LinkedHashMap<>();
            try (var rows = lease.statement().executeQuery()) {
                while (rows.next()) {
                    out.put(groupBy.read(rows, 1, codecs), rows.getLong(2));
                }
            }
            return out;
        }
    }

    public <G> Map<G, Long> groupCount(Col<R, G> groupBy) throws SQLException {
        String sql = "SELECT " + groupBy.name() + ", COUNT(*) FROM " + from() + " GROUP BY " + groupBy.name();
        try (var lease = session.prepare(sql)) {
            var codecs = session.codecs();
            if (predicate != null) {
                predicate.bind(lease.statement(), 0, codecs);
            }
            Map<G, Long> out = new LinkedHashMap<>();
            try (var rows = lease.statement().executeQuery()) {
                while (rows.next()) {
                    out.put(groupBy.read(rows, 1, codecs), rows.getLong(2));
                }
            }
            return out;
        }
    }

    public boolean exists() throws SQLException {
        try (var lease = session.prepare("SELECT 1 FROM " + from() + " LIMIT 1")) {
            if (predicate != null) {
                predicate.bind(lease.statement(), 0, session.codecs());
            }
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
        if (offset != 0 && max == 0) {
            throw new IllegalStateException("Offset requires a limit");
        }
        String sql = "SELECT " + table.allColumnsSql() + " FROM " + from()
                + (order.isEmpty() ? "" : " ORDER BY " + String.join(", ", order))
                + (max == 0 ? "" : " LIMIT " + max + (offset == 0 ? "" : " OFFSET " + offset))
                + (forUpdate ? session.dialect().forUpdateClause() : "");
        try (var lease = session.prepare(sql)) {
            var ps = lease.statement();
            if (max == 0 && session.dialect() != SqlDialect.SQLITE) {
                ps.setFetchSize(TableRepo.DEFAULT_FETCH_SIZE);
            }
            var codecs = session.codecs();
            if (predicate != null) {
                predicate.bind(ps, 0, codecs);
            }
            try (var rows = ps.executeQuery()) {
                while (rows.next()) {
                    visitor.accept(table.readRow(rows, 0, codecs));
                }
            }
        }
    }

    private String from() {
        return session.table(table.name()) + (predicate == null ? "" : " WHERE " + predicate.sql());
    }
}
