package com.aether.database;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Strongly typed column-projection queries that fetch only the requested columns without dragging large BLOBs.
 */
public final class ProjectionSelect {
    private ProjectionSelect() {}

    @FunctionalInterface
    public interface TriConsumer<A, B, C> {
        void accept(A a, B b, C c);
    }

    public static final class One<R extends Record, A> {
        private final SqlSession session;
        private final Col<R, A> c1;
        private TableMeta<R, ?> table;
        private SqlExpr<R> predicate;
        private final List<String> order = new ArrayList<>();
        private int limit;

        One(SqlSession session, Col<R, A> c1) {
            this.session = session;
            this.c1 = c1;
        }

        public One<R, A> from(TableMeta<R, ?> table) { this.table = table; return this; }
        public One<R, A> where(SqlExpr<R> predicate) { this.predicate = predicate; return this; }
        public One<R, A> orderBy(Col<R, ?> col, boolean descending) {
            order.add(col.name() + (descending ? " DESC" : " ASC"));
            return this;
        }
        public One<R, A> limit(int limit) {
            if (limit <= 0) throw new IllegalArgumentException("Limit must be positive");
            this.limit = limit;
            return this;
        }

        public Optional<A> first() throws SQLException {
            List<A> out = new ArrayList<>(1);
            scan(1, out::add);
            return out.isEmpty() ? Optional.empty() : Optional.of(out.getFirst());
        }

        public List<A> list() throws SQLException {
            List<A> out = new ArrayList<>();
            forEach(out::add);
            return out;
        }

        public void forEach(Consumer<A> visitor) throws SQLException {
            scan(limit, visitor);
        }

        private void scan(int max, Consumer<A> visitor) throws SQLException {
            if (table == null) throw new IllegalStateException("Projection requires from(table)");
            String sql = "SELECT " + c1.name() + " FROM " + session.table(table.name())
                    + (predicate == null ? "" : " WHERE " + predicate.sql())
                    + (order.isEmpty() ? "" : " ORDER BY " + String.join(", ", order))
                    + (max == 0 ? "" : " LIMIT ?");
            try (var lease = session.prepare(sql)) {
                var ps = lease.statement();
                var codecs = session.codecs();
                int pos = predicate != null ? predicate.bind(ps, 0, codecs) : 0;
                if (max > 0) {
                    ps.setInt(++pos, max);
                    try (var rs = ps.executeQuery()) {
                        while (rs.next()) {
                            visitor.accept(c1.read(rs, 1, codecs));
                        }
                    }
                } else {
                    session.withStreamingFetch(ps, () -> {
                        try (var rs = ps.executeQuery()) {
                            while (rs.next()) {
                                visitor.accept(c1.read(rs, 1, codecs));
                            }
                        }
                    });
                }
            }
        }
    }

    public static final class Two<R extends Record, A, B> {
        private final SqlSession session;
        private final Col<R, A> c1;
        private final Col<R, B> c2;
        private TableMeta<R, ?> table;
        private SqlExpr<R> predicate;
        private final List<String> order = new ArrayList<>();
        private int limit;

        Two(SqlSession session, Col<R, A> c1, Col<R, B> c2) {
            this.session = session;
            this.c1 = c1;
            this.c2 = c2;
        }

        public Two<R, A, B> from(TableMeta<R, ?> table) { this.table = table; return this; }
        public Two<R, A, B> where(SqlExpr<R> predicate) { this.predicate = predicate; return this; }
        public Two<R, A, B> orderBy(Col<R, ?> col, boolean descending) {
            order.add(col.name() + (descending ? " DESC" : " ASC"));
            return this;
        }
        public Two<R, A, B> limit(int limit) {
            if (limit <= 0) throw new IllegalArgumentException("Limit must be positive");
            this.limit = limit;
            return this;
        }

        public void forEach(BiConsumer<A, B> visitor) throws SQLException {
            if (table == null) throw new IllegalStateException("Projection requires from(table)");
            String sql = "SELECT " + c1.name() + ", " + c2.name() + " FROM " + session.table(table.name())
                    + (predicate == null ? "" : " WHERE " + predicate.sql())
                    + (order.isEmpty() ? "" : " ORDER BY " + String.join(", ", order))
                    + (limit == 0 ? "" : " LIMIT ?");
            try (var lease = session.prepare(sql)) {
                var ps = lease.statement();
                var codecs = session.codecs();
                int pos = predicate != null ? predicate.bind(ps, 0, codecs) : 0;
                if (limit > 0) {
                    ps.setInt(++pos, limit);
                    try (var rs = ps.executeQuery()) {
                        while (rs.next()) {
                            visitor.accept(c1.read(rs, 1, codecs), c2.read(rs, 2, codecs));
                        }
                    }
                } else {
                    session.withStreamingFetch(ps, () -> {
                        try (var rs = ps.executeQuery()) {
                            while (rs.next()) {
                                visitor.accept(c1.read(rs, 1, codecs), c2.read(rs, 2, codecs));
                            }
                        }
                    });
                }
            }
        }
    }

    public static final class Three<R extends Record, A, B, C> {
        private final SqlSession session;
        private final Col<R, A> c1;
        private final Col<R, B> c2;
        private final Col<R, C> c3;
        private TableMeta<R, ?> table;
        private SqlExpr<R> predicate;
        private final List<String> order = new ArrayList<>();
        private int limit;

        Three(SqlSession session, Col<R, A> c1, Col<R, B> c2, Col<R, C> c3) {
            this.session = session;
            this.c1 = c1;
            this.c2 = c2;
            this.c3 = c3;
        }

        public Three<R, A, B, C> from(TableMeta<R, ?> table) { this.table = table; return this; }
        public Three<R, A, B, C> where(SqlExpr<R> predicate) { this.predicate = predicate; return this; }
        public Three<R, A, B, C> orderBy(Col<R, ?> col, boolean descending) {
            order.add(col.name() + (descending ? " DESC" : " ASC"));
            return this;
        }
        public Three<R, A, B, C> limit(int limit) {
            if (limit <= 0) throw new IllegalArgumentException("Limit must be positive");
            this.limit = limit;
            return this;
        }

        public void forEach(TriConsumer<A, B, C> visitor) throws SQLException {
            if (table == null) throw new IllegalStateException("Projection requires from(table)");
            String sql = "SELECT " + c1.name() + ", " + c2.name() + ", " + c3.name()
                    + " FROM " + session.table(table.name())
                    + (predicate == null ? "" : " WHERE " + predicate.sql())
                    + (order.isEmpty() ? "" : " ORDER BY " + String.join(", ", order))
                    + (limit == 0 ? "" : " LIMIT ?");
            try (var lease = session.prepare(sql)) {
                var ps = lease.statement();
                var codecs = session.codecs();
                int pos = predicate != null ? predicate.bind(ps, 0, codecs) : 0;
                if (limit > 0) {
                    ps.setInt(++pos, limit);
                    try (var rs = ps.executeQuery()) {
                        while (rs.next()) {
                            visitor.accept(c1.read(rs, 1, codecs), c2.read(rs, 2, codecs), c3.read(rs, 3, codecs));
                        }
                    }
                } else {
                    session.withStreamingFetch(ps, () -> {
                        try (var rs = ps.executeQuery()) {
                            while (rs.next()) {
                                visitor.accept(c1.read(rs, 1, codecs), c2.read(rs, 2, codecs), c3.read(rs, 3, codecs));
                            }
                        }
                    });
                }
            }
        }
    }
}
